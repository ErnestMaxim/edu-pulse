package ingeststatic.ingest;

import ingestcore.TestPdfs;
import ingestcore.chunk.BlockParser;
import ingestcore.chunk.StructureAwareChunker;
import ingestcore.ingest.InMemoryChunkStore;
import ingestcore.ingest.IngestResult;
import ingestcore.ingest.IngestResult.Status;
import ingestcore.ingest.MetadataKeys;
import ingestcore.pdf.ColumnAwarePdfReader;
import ingestcore.pdf.PdfLoader;
import ingestcore.source.InvalidDocumentException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IngestionServiceTest {

    @TempDir
    Path root;
    /** Resource folder for a second, independent service (kept outside {@link #root}). */
    @TempDir
    Path freshRoot;
    InMemoryChunkStore store;
    IngestionService service;

    @BeforeEach
    void setUp() {
        store = new InMemoryChunkStore();
        service = new IngestionService(root, new PdfLoader(10), new ColumnAwarePdfReader(), new BlockParser(),
                new StructureAwareChunker(200, 30, 20), store, "test-embedding-model",
                Clock.fixed(Instant.parse("2026-11-28T10:00:00Z"), ZoneOffset.UTC));
    }

    private Path write(String relative, byte[] bytes) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.write(file, bytes);
    }

    @Test
    void samplePdfProducesExpectedChunksWithCompleteMetadata() throws Exception {
        write("upt/internal_policy/regulament-examene.pdf", TestPdfs.regulation(4));

        IngestResult.Report report = service.ingestAll();

        assertThat(report.ingested()).isEqualTo(1);
        IngestResult result = report.files().getFirst();
        assertThat(result.status()).isEqualTo(Status.INGESTED);
        // 4 pages x 3 articles, each article ~95 tokens (heading + two 3-line paragraphs). With 200-token
        // chunks a new chunk starts at a heading once the current one is half full (100 tokens), and the
        // ~16-token overlap pushes every chunk past that point: exactly one chunk per article.
        assertThat(result.chunks()).isEqualTo(EXPECTED_REGULATION_CHUNKS);
        assertThat(store.chunks).hasSize(EXPECTED_REGULATION_CHUNKS);

        List<Document> docs = store.chunks.values().stream()
                .sorted(Comparator.comparingInt(d -> (Integer) d.getMetadata().get(MetadataKeys.CHUNK_INDEX)))
                .toList();
        for (int i = 0; i < docs.size(); i++) {
            var m = docs.get(i).getMetadata();
            assertThat(m).containsKeys(MetadataKeys.ALL.toArray(String[]::new));
            assertThat(m.values()).doesNotContainNull();
            assertThat(m.get(MetadataKeys.CHUNK_INDEX)).isEqualTo(i);
            assertThat(m.get(MetadataKeys.DOC_ID)).isEqualTo("upt/internal_policy/regulament-examene.pdf");
            assertThat(m.get(MetadataKeys.TENANT_ID)).isEqualTo("upt");
            assertThat(m.get(MetadataKeys.DOC_CATEGORY)).isEqualTo("INTERNAL_POLICY");
            assertThat(m.get(MetadataKeys.VERSION)).isEqualTo(1);
            assertThat(m.get(MetadataKeys.SOURCE)).isEqualTo("regulament-examene.pdf");
            assertThat(m.get(MetadataKeys.TITLE)).isEqualTo("Regulation on Examinations");
            assertThat(m.get(MetadataKeys.LANGUAGE)).isEqualTo("en");
            assertThat(m.get(MetadataKeys.EMBEDDING_MODEL)).isEqualTo("test-embedding-model");
            assertThat(m.get(MetadataKeys.INGESTED_AT)).isEqualTo("2026-11-28T10:00:00Z");
            assertThat((String) m.get(MetadataKeys.CHECKSUM)).hasSize(64);
            assertThat((Integer) m.get(MetadataKeys.PAGE)).isBetween(1, 4);
            assertThat((String) m.get(MetadataKeys.SECTION_PATH)).startsWith("CHAPTER I General provisions");
            assertThat(docs.get(i).getText()).doesNotContain("University Regulation on Examinations");
        }
        assertThat(docs.getLast().getMetadata().get(MetadataKeys.PAGE_END)).isEqualTo(4);
        assertThat(store.manifest).containsKey("upt/internal_policy/regulament-examene.pdf");
    }

    static final int EXPECTED_REGULATION_CHUNKS = 12;

    @Test
    void ingestingTwiceCreatesNoDuplicates() throws Exception {
        write("_shared/external_regulation/reg.pdf", TestPdfs.regulation(2));
        write("_shared/accreditation_standard/table.pdf", TestPdfs.table());

        IngestResult.Report first = service.ingestAll();
        int count = store.chunks.size();
        IngestResult.Report second = service.ingestAll();

        assertThat(first.ingested()).isEqualTo(2);
        assertThat(second.ingested()).isZero();
        assertThat(second.unchanged()).isEqualTo(2);
        assertThat(store.chunks).hasSize(count);
        assertThat(store.replaceCalls).isEqualTo(2);
    }

    @Test
    void chunkIdsAreDeterministic() {
        assertThat(IngestionService.chunkId("a/b/c.pdf", "abc", 3))
                .isEqualTo(IngestionService.chunkId("a/b/c.pdf", "abc", 3))
                .isNotEqualTo(IngestionService.chunkId("a/b/c.pdf", "abc", 4))
                .isNotEqualTo(IngestionService.chunkId("a/b/c.pdf", "abd", 3));
    }

    @Test
    void corruptAndNonPdfFilesAreRejectedWithClearErrorAndNothingIsStored() throws Exception {
        write("upt/audit_report/corrupt.pdf", TestPdfs.corrupt());
        write("upt/audit_report/renamed.pdf", TestPdfs.notAPdf());
        write("upt/audit_report/notes.txt", "hello".getBytes());
        write("misplaced.pdf", TestPdfs.table());

        IngestResult.Report report = service.ingestAll();

        assertThat(report.failed()).isEqualTo(4);
        assertThat(report.files()).extracting(IngestResult::path, IngestResult::message)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("misplaced.pdf",
                                "'misplaced.pdf' must be placed at <tenant>/<category>/<file>.pdf, for example upt/internal_policy/regulament.pdf"),
                        org.assertj.core.groups.Tuple.tuple("upt/audit_report/corrupt.pdf",
                                report.files().stream().filter(f -> f.path().endsWith("corrupt.pdf")).findFirst()
                                        .orElseThrow().message()),
                        org.assertj.core.groups.Tuple.tuple("upt/audit_report/notes.txt",
                                "Unsupported file type .txt for 'upt/audit_report/notes.txt': only PDF files are ingested"),
                        org.assertj.core.groups.Tuple.tuple("upt/audit_report/renamed.pdf",
                                "Not a PDF file: the %PDF- header is missing"));
        assertThat(report.files().stream().filter(f -> f.path().endsWith("corrupt.pdf")).findFirst().orElseThrow()
                .message()).startsWith("Corrupt or unreadable PDF");
        assertThat(store.chunks).isEmpty();
        assertThat(store.embedCalls).isZero();
        assertThat(store.replaceCalls).isZero();
    }

    @Test
    void hiddenFilesAndReadmesAreNotTreatedAsDocuments() throws Exception {
        write("README.md", "# Resource folder".getBytes());
        write("upt/Readme.txt", "notes".getBytes());
        write("upt/internal_policy/.DS_Store", new byte[]{1});
        write("upt/internal_policy/a.pdf", TestPdfs.table());

        IngestResult.Report report = service.ingestAll();

        assertThat(report.files()).extracting(IngestResult::path).containsExactly("upt/internal_policy/a.pdf");
        assertThat(report.failed()).isZero();
    }

    @Test
    void oneBadFileDoesNotStopTheBatch() throws Exception {
        write("upt/internal_policy/a.pdf", TestPdfs.table());
        write("upt/internal_policy/b.pdf", TestPdfs.corrupt());
        write("upt/internal_policy/c.pdf", TestPdfs.twoColumn());

        IngestResult.Report report = service.ingestAll();

        assertThat(report.ingested()).isEqualTo(2);
        assertThat(report.failed()).isEqualTo(1);
    }

    private static final String DOC = "upt/internal_policy/a.pdf";

    /** Chunk count a fresh ingest of {@code pdf} produces, in a separate store. */
    private int freshChunkCount(byte[] pdf) throws Exception {
        Path file = freshRoot.resolve(DOC);
        Files.createDirectories(file.getParent());
        Files.write(file, pdf);
        var fresh = new IngestionService(freshRoot, new PdfLoader(10), new ColumnAwarePdfReader(), new BlockParser(),
                new StructureAwareChunker(200, 30, 20), new InMemoryChunkStore(), "test-embedding-model",
                Clock.systemUTC());
        return fresh.ingestAll().files().getFirst().chunks();
    }

    private String allText() {
        return store.chunksOf(DOC).stream().map(Document::getText).reduce("", String::concat);
    }

    @Test
    void changedFileReplacesOldChunksWithTheExpectedCount() throws Exception {
        Path file = write(DOC, TestPdfs.table());
        service.ingestAll();
        int oldCount = store.chunks.size();
        String oldChecksum = store.find(DOC).orElseThrow().checksum();
        assertThat(allText()).contains("Retention periods");
        Files.write(file, TestPdfs.regulation(2));

        IngestResult.Report report = service.ingestAll();

        int expected = freshChunkCount(TestPdfs.regulation(2));
        assertThat(report.updated()).isEqualTo(1);
        IngestResult result = report.files().getFirst();
        assertThat(result.status()).isEqualTo(Status.UPDATED);
        assertThat(result.previousChunks()).isEqualTo(oldCount);
        assertThat(result.chunks()).isEqualTo(expected).isNotEqualTo(oldCount);
        assertThat(result.message()).isEqualTo("Replaced version 1 with version 2");
        // Old text gone, new text present, exactly the new version's chunks.
        assertThat(store.chunks).hasSize(expected);
        assertThat(allText()).doesNotContain("Retention periods").contains("Article 1", "Article 6");
        assertThat(store.chunks.values()).allSatisfy(d -> {
            assertThat(d.getMetadata().get(MetadataKeys.VERSION)).isEqualTo(2);
            assertThat(d.getMetadata().get(MetadataKeys.CHECKSUM)).isNotEqualTo(oldChecksum);
        });
        assertThat(store.manifest.get(DOC).version()).isEqualTo(2);
        assertThat(store.manifest.get(DOC).chunkCount()).isEqualTo(expected);
    }

    @Test
    void unchangedFileWritesNothing() throws Exception {
        write(DOC, TestPdfs.table());
        service.ingestAll();
        var before = List.copyOf(store.chunks.values());

        IngestResult.Report report = service.ingestAll();

        assertThat(report.unchanged()).isEqualTo(1);
        assertThat(report.files().getFirst().message()).isEqualTo("Same checksum as stored version 1");
        assertThat(store.embedCalls).isEqualTo(1);
        assertThat(store.replaceCalls).isEqualTo(1);
        assertThat(store.chunks.values()).containsExactlyElementsOf(before);
    }

    @Test
    void failureWhileEmbeddingAnUpdateKeepsThePreviousVersion() throws Exception {
        assertFailedUpdateKeepsPreviousVersion(() -> store.failOnEmbed = new IllegalStateException("provider down"),
                "provider down");
    }

    @Test
    void failureWhileReplacingKeepsThePreviousVersion() throws Exception {
        assertFailedUpdateKeepsPreviousVersion(() -> store.failOnReplace = new IllegalStateException("insert failed"),
                "insert failed");
    }

    private void assertFailedUpdateKeepsPreviousVersion(Runnable breakStore, String reason) throws Exception {
        Path file = write(DOC, TestPdfs.table());
        service.ingestAll();
        var before = List.copyOf(store.chunks.values());
        var manifestBefore = store.manifest.get(DOC);
        Files.write(file, TestPdfs.regulation(2));
        breakStore.run();

        IngestResult result = service.ingestAll().files().getFirst();

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.message()).contains(reason).endsWith("previous version 1 kept (" + before.size() + " chunks)");
        assertThat(result.chunks()).isEqualTo(before.size());
        assertThat(store.chunks.values()).containsExactlyElementsOf(before);
        assertThat(store.manifest.get(DOC)).isEqualTo(manifestBefore);

        // Once the store works again, the next run applies the update.
        store.failOnEmbed = null;
        store.failOnReplace = null;
        assertThat(service.ingestAll().updated()).isEqualTo(1);
    }

    @Test
    void concurrentChangeOfTheStoredVersionIsRejected() throws Exception {
        Path file = write(DOC, TestPdfs.table());
        service.ingestAll();
        Files.write(file, TestPdfs.regulation(1));
        store.failOnReplace = new ingestcore.store.ChunkStore.ConcurrentUpdateException(DOC, "a", "b");

        IngestResult result = service.ingestAll().files().getFirst();

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.message()).startsWith("Document " + DOC + " was changed by another update");
    }

    @Test
    void tableRowsSurviveIntoChunks() throws Exception {
        write("upt/internal_policy/retention.pdf", TestPdfs.table());
        service.ingestAll();
        String text = store.chunks.values().iterator().next().getText();
        assertThat(text).containsPattern("Final grades {3,}Permanent {3,}Registrar");
        assertThat(store.chunks.values().iterator().next().getMetadata().get(MetadataKeys.SECTION_PATH))
                .isEqualTo("Article 7");
    }

    @Test
    void singleFileEndpointRejectsTraversal() {
        assertThatThrownBy(() -> service.ingestRelative("../outside.pdf"))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("leaves");
    }
}
