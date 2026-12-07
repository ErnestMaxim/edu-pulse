package ingestdynamic.ingest;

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
import ingestcore.store.ChunkStore.NewVersion;
import ingestcore.store.ChunkStore.StoredDocument;
import ingestdynamic.extract.ContentExtractor;
import ingestdynamic.extract.ExtractedDocument;
import ingestdynamic.fetch.FetchException;
import ingestdynamic.fetch.FetchedResource;
import ingestdynamic.fetch.SafeFetcher;
import ingestdynamic.source.GitHubDocs;
import ingestdynamic.source.GitHubDocs.RepoFile;
import ingestdynamic.source.RemoteDocId;
import ingestdynamic.source.RemoteSource;
import ingestdynamic.source.SourceRequest;
import ingestdynamic.source.SourceType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Story 2 pipeline for Internet sources: fetch, clean, parse, chunk, embed, store.
 *
 * <p>A batch is processed one source at a time. A source that fails (invalid entry, refused URL, timeout,
 * HTTP error, unreadable content) is logged with its URL and the reason and reported as {@code FAILED}; the
 * batch goes on with the next source. A {@code GITHUB_DOCS} source expands to one document per Markdown file,
 * and each file succeeds or fails on its own.
 *
 * <p>Web pages and PDFs share the chunker, the language detection and the store with ingest-static. Every chunk
 * gets the full metadata schema plus {@code source_url} and {@code fetch_date}.
 *
 * <p>Versioning (S2-T2): a checksum equal to the latest stored version means nothing is written. A changed source
 * becomes version {@code previous + 1} with {@code is_latest=true} and {@code valid_from = now}; in the same
 * transaction the previous chunks are kept but marked {@code is_latest=false} (unlike static files, which are
 * replaced). A failure at any step leaves the previous version stored and still latest. For web pages and
 * Markdown the checksum is taken over the extracted text, so a page whose markup changes but whose content does
 * not (ads, tokens, timestamps in the layout) is not re-embedded. For PDFs it is the SHA-256 of the file, as in
 * ingest-static.
 */
public class RemoteIngestionService {

    private static final Logger log = LoggerFactory.getLogger(RemoteIngestionService.class);
    static final int FIRST_VERSION = 1;

    private final SafeFetcher fetcher;
    private final GitHubDocs github;
    private final ContentExtractor extractor;
    private final PdfLoader pdfLoader;
    private final ColumnAwarePdfReader pdfReader;
    private final BlockParser blockParser;
    private final StructureAwareChunker chunker;
    private final ChunkStore store;
    private final String embeddingModel;
    private final Clock clock;
    private final ReentrantLock runLock = new ReentrantLock();

    public RemoteIngestionService(SafeFetcher fetcher, GitHubDocs github, ContentExtractor extractor,
                                  PdfLoader pdfLoader, ColumnAwarePdfReader pdfReader, BlockParser blockParser,
                                  StructureAwareChunker chunker, ChunkStore store, String embeddingModel,
                                  Clock clock) {
        this.fetcher = fetcher;
        this.github = github;
        this.extractor = extractor;
        this.pdfLoader = pdfLoader;
        this.pdfReader = pdfReader;
        this.blockParser = blockParser;
        this.chunker = chunker;
        this.store = store;
        this.embeddingModel = embeddingModel;
        this.clock = clock;
    }

    /** Ingests the sources one by one; a failed source is logged and the batch continues. */
    public IngestResult.Report ingestBatch(List<SourceRequest> requests) {
        if (!runLock.tryLock()) {
            throw new IngestionInProgressException();
        }
        try {
            List<IngestResult> results = new ArrayList<>();
            for (SourceRequest request : requests) {
                results.addAll(ingest(request));
            }
            IngestResult.Report report = IngestResult.Report.of(results);
            log.info("Remote ingestion batch finished: {} sources, {} ingested, {} unchanged, {} updated, {} failed",
                    requests.size(), report.ingested(), report.unchanged(), report.updated(), report.failed());
            return report;
        } finally {
            runLock.unlock();
        }
    }

    List<IngestResult> ingest(SourceRequest request) {
        String display = request == null || request.url() == null ? "(no url)" : request.url();
        RemoteSource source;
        try {
            source = RemoteSource.from(request);
        } catch (InvalidDocumentException e) {
            log.warn("failed {}: {}", display, e.getMessage());
            return List.of(new IngestResult(display, Status.FAILED, null, 0, 0, e.getMessage()));
        }
        if (source.type() != SourceType.GITHUB_DOCS) {
            return List.of(ingestOne(source, source.url(), source.url(), source.type(), Map.of()));
        }
        List<RepoFile> files;
        try {
            files = github.list(source);
        } catch (FetchException | InvalidDocumentException e) {
            log.warn("failed {}: {}", display, reason(e));
            return List.of(new IngestResult(display, Status.FAILED, null, 0, 0, reason(e)));
        } catch (RuntimeException e) {
            log.error("failed {}: unexpected error", display, e);
            return List.of(new IngestResult(display, Status.FAILED, null, 0, 0, "Unexpected error: " + e.getMessage()));
        }
        log.info("{}: {} Markdown files", display, files.size());
        List<IngestResult> results = new ArrayList<>(files.size());
        for (RepoFile f : files) {
            results.add(ingestOne(source, f.htmlUrl(), f.rawUrl(), SourceType.MARKDOWN, github.headers()));
        }
        return results;
    }

    /**
     * Ingests one document.
     *
     * @param documentUrl the URL a reader would open; becomes {@code source_url} and {@code doc_id}
     * @param fetchUrl    the URL the content is downloaded from (the raw file for GitHub)
     */
    IngestResult ingestOne(RemoteSource source, URI documentUrl, URI fetchUrl, SourceType type,
                           Map<String, String> headers) {
        String display = documentUrl.toString();
        String docId = RemoteDocId.of(documentUrl);
        StoredDocument previous = null;
        try {
            FetchedResource fetched = fetcher.fetch(fetchUrl, headers);
            Parsed parsed = parse(fetched, type == SourceType.AUTO ? detect(fetched) : type);

            Optional<StoredDocument> stored = store.find(docId);
            if (stored.isPresent()) {
                previous = stored.get();
                if (previous.checksum().equals(parsed.checksum())) {
                    log.info("skipped (unchanged) {} [{} chunks, version {}]", display, previous.chunkCount(),
                            previous.version());
                    return new IngestResult(display, Status.UNCHANGED, docId, previous.chunkCount(), 0,
                            "Same checksum as stored version " + previous.version());
                }
            }
            int version = previous == null ? FIRST_VERSION : previous.version() + 1;

            List<Chunk> chunks = chunker.chunk(parsed.blocks());
            if (chunks.isEmpty()) {
                throw new InvalidDocumentException(parsed.type() == SourceType.PDF
                        ? "No extractable text (scanned PDF? OCR is not supported)"
                        : "No readable text left after removing boilerplate");
            }
            Instant now = clock.instant();
            String sourceName = RemoteDocId.sourceName(documentUrl);
            String title = parsed.title() != null && !parsed.title().isBlank() ? parsed.title() : sourceName;
            String language = LanguageDetector.detect(
                    chunks.stream().limit(20).map(Chunk::text).collect(Collectors.joining("\n")));
            List<Document> documents = new ArrayList<>(chunks.size());
            for (Chunk c : chunks) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put(MetadataKeys.DOC_ID, docId);
                m.put(MetadataKeys.VERSION, version);
                m.put(MetadataKeys.SOURCE, sourceName);
                m.put(MetadataKeys.PAGE, c.page());
                m.put(MetadataKeys.PAGE_END, c.pageEnd());
                m.put(MetadataKeys.CHUNK_INDEX, c.index());
                m.put(MetadataKeys.CHECKSUM, parsed.checksum());
                m.put(MetadataKeys.TENANT_ID, source.tenantId());
                m.put(MetadataKeys.DOC_CATEGORY, source.category().name());
                m.put(MetadataKeys.TITLE, title);
                m.put(MetadataKeys.SECTION_PATH, c.sectionPath());
                m.put(MetadataKeys.LANGUAGE, language);
                m.put(MetadataKeys.EMBEDDING_MODEL, embeddingModel);
                m.put(MetadataKeys.INGESTED_AT, now.toString());
                m.put(MetadataKeys.IS_LATEST, true);
                m.put(MetadataKeys.VALID_FROM, now.toString());
                m.put(MetadataKeys.SOURCE_URL, documentUrl.toString());
                m.put(MetadataKeys.FETCH_DATE, fetched.fetchedAt().toString());
                documents.add(new Document(chunkId(docId, version, parsed.checksum(), c.index()), c.text(), m));
            }
            List<EmbeddedChunk> embedded = store.embed(documents);
            NewVersion added = store.addVersion(docId, previous == null ? null : previous.checksum(), embedded,
                    new ManifestEntry(docId, source.tenantId(), source.category().name(), parsed.checksum(),
                            version, embeddingModel, documents.size(), now));
            if (previous == null) {
                log.info("ingested {} [{}, {} chunks, {}]", display, parsed.type(), added.newChunks(), language);
                return new IngestResult(display, Status.INGESTED, docId, added.newChunks(), 0, null);
            }
            log.info("updated {} [{} -> {} chunks, version {} -> {}, version {} kept]", display,
                    added.supersededChunks(), added.newChunks(), previous.version(), version, previous.version());
            return new IngestResult(display, Status.UPDATED, docId, added.newChunks(), added.supersededChunks(),
                    "Added version " + version + "; version " + previous.version() + " kept as not latest");
        } catch (FetchException | InvalidDocumentException | ConcurrentUpdateException e) {
            previous = previous != null ? previous : storedVersion(docId);
            log.warn("failed {}: {}{}", display, reason(e), kept(previous));
            return failed(display, docId, previous, reason(e));
        } catch (Exception e) {
            previous = previous != null ? previous : storedVersion(docId);
            log.error("failed {}: unexpected error{}", display, kept(previous), e);
            return failed(display, docId, previous, "Unexpected error: " + e.getMessage());
        }
    }

    /**
     * The stored version of a document that failed before it was looked up (timeout, HTTP error, unreadable
     * content), so the report says it is kept. {@code null} if there is none or the store cannot be read.
     */
    private StoredDocument storedVersion(String docId) {
        try {
            return store.find(docId).orElse(null);
        } catch (RuntimeException e) {
            log.debug("could not look up stored version of {}", docId, e);
            return null;
        }
    }

    /** Content ready to chunk. */
    private record Parsed(SourceType type, String title, List<Block> blocks, String checksum) {
    }

    private Parsed parse(FetchedResource fetched, SourceType type) throws java.io.IOException {
        return switch (type) {
            case PDF -> {
                ReadResult read;
                try (PDDocument pdf = pdfLoader.open(fetched.body())) {
                    read = pdfReader.read(pdf);
                }
                yield new Parsed(type, read.title(), blockParser.parse(read.pages()),
                        PdfLoader.sha256(fetched.body()));
            }
            case WEB_PAGE -> textual(type, extractor.html(fetched.body(), fetched.charset().orElse(null),
                    fetched.finalUri().toString()));
            case MARKDOWN -> textual(type, extractor.markdown(fetched.text()));
            case AUTO, GITHUB_DOCS -> throw new IllegalArgumentException("Not a document type: " + type);
        };
    }

    private static Parsed textual(SourceType type, ExtractedDocument doc) {
        String content = (doc.title() == null ? "" : doc.title()) + "\n" + doc.text();
        return new Parsed(type, doc.title(), doc.blocks(), PdfLoader.sha256(content.getBytes(StandardCharsets.UTF_8)));
    }

    /** Decides the type of an {@code AUTO} source from the response. */
    static SourceType detect(FetchedResource r) {
        String media = r.mediaType();
        String path = r.finalUri().getPath() == null ? "" : r.finalUri().getPath().toLowerCase(Locale.ROOT);
        if (media.equals("application/pdf") || startsWithPdfHeader(r.body())) {
            return SourceType.PDF;
        }
        if (media.equals("text/markdown") || media.equals("text/x-markdown")
                || (media.equals("text/plain") || media.isEmpty())
                && (path.endsWith(".md") || path.endsWith(".markdown"))) {
            return SourceType.MARKDOWN;
        }
        if (media.equals("text/html") || media.equals("application/xhtml+xml")) {
            return SourceType.WEB_PAGE;
        }
        throw new InvalidDocumentException("Unsupported content type '" + (media.isEmpty() ? "(none)" : media)
                + "': expected an HTML page, a PDF or a Markdown file");
    }

    private static boolean startsWithPdfHeader(byte[] body) {
        return body.length >= 5 && body[0] == '%' && body[1] == 'P' && body[2] == 'D' && body[3] == 'F'
                && body[4] == '-';
    }

    /**
     * Deterministic chunk id (UUID v3). Unlike ingest-static the version is part of it: old versions stay in the
     * table, so content that changes back to an earlier text (v1, v2, then v1 again as v3) must not reuse the ids
     * of the kept v1 rows.
     */
    static String chunkId(String docId, int version, String checksum, int chunkIndex) {
        return UUID.nameUUIDFromBytes((docId + "|v" + version + "|" + checksum + "|" + chunkIndex)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String reason(RuntimeException e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static IngestResult failed(String display, String docId, StoredDocument previous, String reason) {
        return new IngestResult(display, Status.FAILED, docId, previous == null ? 0 : previous.chunkCount(), 0,
                reason + kept(previous));
    }

    private static String kept(StoredDocument previous) {
        return previous == null ? ""
                : "; previous version " + previous.version() + " kept (" + previous.chunkCount() + " chunks)";
    }

    /** Another batch is already running. */
    public static class IngestionInProgressException extends RuntimeException {
        public IngestionInProgressException() {
            super("A remote ingestion batch is already in progress");
        }
    }
}
