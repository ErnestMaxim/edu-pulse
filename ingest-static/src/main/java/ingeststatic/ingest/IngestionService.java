package ingeststatic.ingest;

import ingestcore.chunk.Block;
import ingestcore.chunk.BlockParser;
import ingestcore.chunk.Chunk;
import ingestcore.chunk.StructureAwareChunker;
import ingestcore.ingest.IngestResult;
import ingestcore.ingest.IngestResult.Status;
import ingestcore.ingest.LanguageDetector;
import ingestcore.ingest.MetadataKeys;
import ingestcore.pdf.ColumnAwarePdfReader;
import ingestcore.pdf.ColumnAwarePdfReader.ReadResult;
import ingestcore.pdf.PdfLoader;
import ingestcore.source.InvalidDocumentException;
import ingestcore.store.ChunkStore;
import ingestcore.store.ChunkStore.ConcurrentUpdateException;
import ingestcore.store.ChunkStore.EmbeddedChunk;
import ingestcore.store.ChunkStore.ManifestEntry;
import ingestcore.store.ChunkStore.Replacement;
import ingestcore.store.ChunkStore.StoredDocument;
import ingeststatic.source.SourcePath;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Story 1 pipeline for files in the resource folder: checksum, validate, parse, chunk, embed, store.
 *
 * <p>Idempotent: a file whose SHA-256 equals the checksum on its stored chunks is skipped before parsing.
 *
 * <p>Update process (S1-T2): a file whose checksum differs is parsed, chunked and embedded outside any
 * transaction; then, in one transaction, its old chunks are deleted and the new ones inserted, with the version
 * incremented. A failure at any step keeps the previous version. Chunk ids are derived from
 * {@code doc_id + checksum + chunk_index}, so each version has its own ids.
 *
 * <p>Static files are replaced, not versioned side by side (that is S2-T2, for remote sources only), so their
 * chunks are always {@code is_latest=true} and stay visible to the retrieval default.
 */
public class IngestionService {

    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);
    static final int FIRST_VERSION = 1;

    private final Path root;
    private final PdfLoader loader;
    private final ColumnAwarePdfReader reader;
    private final BlockParser parser;
    private final StructureAwareChunker chunker;
    private final ChunkStore store;
    private final String embeddingModel;
    private final Clock clock;
    private final ReentrantLock runLock = new ReentrantLock();

    public IngestionService(Path root, PdfLoader loader, ColumnAwarePdfReader reader, BlockParser parser,
                            StructureAwareChunker chunker, ChunkStore store, String embeddingModel, Clock clock) {
        this.root = root.toAbsolutePath().normalize();
        this.loader = loader;
        this.reader = reader;
        this.parser = parser;
        this.chunker = chunker;
        this.store = store;
        this.embeddingModel = embeddingModel;
        this.clock = clock;
    }

    /** Ingests every file under the resource folder, one by one; a failed file does not stop the run. */
    public IngestResult.Report ingestAll() {
        if (!runLock.tryLock()) {
            throw new IngestionInProgressException();
        }
        try {
            if (!Files.isDirectory(root)) {
                throw new IllegalStateException("Resource folder does not exist: " + root);
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> !isIgnored(p.getFileName().toString()))
                        .sorted()
                        .toList();
            }
            List<IngestResult> results = new ArrayList<>();
            for (Path file : files) {
                results.add(ingest(file));
            }
            IngestResult.Report report = IngestResult.Report.of(results);
            log.info("Ingestion run finished: {} ingested, {} unchanged, {} updated, {} failed",
                    report.ingested(), report.unchanged(), report.updated(), report.failed());
            return report;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            runLock.unlock();
        }
    }

    /** Ingests one file given relative to the resource folder; rejects paths that leave the folder. */
    public IngestResult ingestRelative(String relativePath) {
        Path file = root.resolve(relativePath).normalize();
        if (!file.startsWith(root)) {
            throw new InvalidDocumentException("Path leaves the resource folder: " + relativePath);
        }
        if (!Files.isRegularFile(file)) {
            throw new InvalidDocumentException("No such file in the resource folder: " + relativePath);
        }
        if (!runLock.tryLock()) {
            throw new IngestionInProgressException();
        }
        try {
            return ingest(file);
        } finally {
            runLock.unlock();
        }
    }

    public List<ManifestEntry> manifest() {
        return store.manifest();
    }

    IngestResult ingest(Path file) {
        String display = root.relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        SourcePath source = null;
        StoredDocument previous = null;
        try {
            source = SourcePath.of(root, file);
            byte[] bytes = loader.readBytes(file);
            String checksum = PdfLoader.sha256(bytes);

            Optional<StoredDocument> stored = store.find(source.docId());
            if (stored.isPresent()) {
                previous = stored.get();
                if (previous.checksum().equals(checksum)) {
                    log.info("skipped (unchanged) {} [{} chunks, version {}]", source.docId(), previous.chunkCount(),
                            previous.version());
                    return new IngestResult(display, Status.UNCHANGED, source.docId(), previous.chunkCount(), 0,
                            "Same checksum as stored version " + previous.version());
                }
            }
            int version = previous == null ? FIRST_VERSION : previous.version() + 1;

            // Slow work first, outside any transaction: parse, chunk, embed. A failure here writes nothing.
            ReadResult read;
            try (PDDocument pdf = loader.open(bytes)) {
                read = reader.read(pdf);
            }
            List<Block> blocks = parser.parse(read.pages());
            List<Chunk> chunks = chunker.chunk(blocks);
            if (chunks.isEmpty()) {
                throw new InvalidDocumentException("No extractable text (scanned PDF? OCR is not supported)");
            }

            Instant now = clock.instant();
            String title = read.title() != null ? read.title() : stripExtension(source.fileName());
            String language = LanguageDetector.detect(
                    chunks.stream().limit(20).map(Chunk::text).collect(Collectors.joining("\n")));
            List<Document> documents = new ArrayList<>(chunks.size());
            for (Chunk c : chunks) {
                documents.add(new Document(chunkId(source.docId(), checksum, c.index()), c.text(),
                        metadata(source, checksum, version, title, language, c, now)));
            }
            List<EmbeddedChunk> embedded = store.embed(documents);

            // Then one short transaction: delete the old chunks, insert the new ones, update the manifest.
            Replacement replaced = store.replace(source.docId(), previous == null ? null : previous.checksum(),
                    embedded, new ManifestEntry(source.docId(), source.tenantId(), source.category().name(),
                            checksum, version, embeddingModel, documents.size(), now));
            if (previous == null) {
                log.info("ingested {} [{} chunks, {} pages, {}]", source.docId(), replaced.newChunks(),
                        read.pages().size(), language);
                return new IngestResult(display, Status.INGESTED, source.docId(), replaced.newChunks(), 0, null);
            }
            log.info("updated {} [{} -> {} chunks, version {} -> {}]", source.docId(), replaced.oldChunks(),
                    replaced.newChunks(), previous.version(), version);
            return new IngestResult(display, Status.UPDATED, source.docId(), replaced.newChunks(),
                    replaced.oldChunks(), "Replaced version " + previous.version() + " with version " + version);
        } catch (InvalidDocumentException | ConcurrentUpdateException e) {
            log.warn("failed {}: {}{}", display, e.getMessage(), kept(previous));
            return failed(display, source, previous, e.getMessage());
        } catch (Exception e) {
            log.error("failed {}: unexpected error{}", display, kept(previous), e);
            return failed(display, source, previous, "Unexpected error: " + e.getMessage());
        }
    }

    private static IngestResult failed(String display, SourcePath source, StoredDocument previous, String reason) {
        return new IngestResult(display, Status.FAILED, source == null ? null : source.docId(),
                previous == null ? 0 : previous.chunkCount(), 0, reason + kept(previous));
    }

    /** Suffix for failure messages: a failed update keeps the stored version. */
    private static String kept(StoredDocument previous) {
        return previous == null ? ""
                : "; previous version " + previous.version() + " kept (" + previous.chunkCount() + " chunks)";
    }

    /** Hidden files (.DS_Store, .gitkeep) and README files describing the folder are not documents. */
    static boolean isIgnored(String fileName) {
        return fileName.startsWith(".") || fileName.toLowerCase(java.util.Locale.ROOT).startsWith("readme");
    }

    /** Deterministic chunk id (UUID v3), so re-running the same content upserts the same rows. */
    static String chunkId(String docId, String checksum, int chunkIndex) {
        return UUID.nameUUIDFromBytes((docId + "|" + checksum + "|" + chunkIndex).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    private Map<String, Object> metadata(SourcePath source, String checksum, int version, String title,
                                         String language, Chunk c, Instant now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(MetadataKeys.DOC_ID, source.docId());
        m.put(MetadataKeys.VERSION, version);
        m.put(MetadataKeys.SOURCE, source.fileName());
        m.put(MetadataKeys.PAGE, c.page());
        m.put(MetadataKeys.PAGE_END, c.pageEnd());
        m.put(MetadataKeys.CHUNK_INDEX, c.index());
        m.put(MetadataKeys.CHECKSUM, checksum);
        m.put(MetadataKeys.TENANT_ID, source.tenantId());
        m.put(MetadataKeys.DOC_CATEGORY, source.category().name());
        m.put(MetadataKeys.TITLE, title);
        m.put(MetadataKeys.SECTION_PATH, c.sectionPath());
        m.put(MetadataKeys.LANGUAGE, language);
        m.put(MetadataKeys.EMBEDDING_MODEL, embeddingModel);
        m.put(MetadataKeys.INGESTED_AT, now.toString());
        m.put(MetadataKeys.IS_LATEST, true);
        m.put(MetadataKeys.VALID_FROM, now.toString());
        return m;
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Another run is already in progress. */
    public static class IngestionInProgressException extends RuntimeException {
        public IngestionInProgressException() {
            super("An ingestion run is already in progress");
        }
    }
}
