package ingeststatic.store;

import ingestcore.TestPdfs;
import ingestcore.chunk.BlockParser;
import ingestcore.chunk.StructureAwareChunker;
import ingestcore.ingest.IngestResult;
import ingestcore.pdf.ColumnAwarePdfReader;
import ingestcore.pdf.PdfLoader;
import ingestcore.store.PgChunkStore;
import ingeststatic.ingest.IngestionService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/** End to end against a real pgvector database. Skipped when Docker is not available. */
@Testcontainers(disabledWithoutDocker = true)
class PgChunkStoreIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withInitScript("init-extensions.sql");

    private static final int DIMENSIONS = 8;

    @TempDir
    Path root;
    JdbcClient jdbc;
    FakeEmbeddingModel embeddings;
    IngestionService service;

    @BeforeEach
    void setUp() {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        JdbcTemplate jdbcTemplate = new JdbcTemplate(ds);
        jdbcTemplate.execute("DROP TABLE IF EXISTS public.vector_store");
        jdbcTemplate.execute("DROP TABLE IF EXISTS ingest_manifest");
        jdbc = JdbcClient.create(jdbcTemplate);
        embeddings = new FakeEmbeddingModel();
        PgVectorStore vectorStore = PgVectorStore.builder(jdbcTemplate, embeddings)
                .dimensions(DIMENSIONS).initializeSchema(true).build();
        vectorStore.afterPropertiesSet();
        PgChunkStore store = new PgChunkStore(embeddings, jdbcTemplate,
                new TransactionTemplate(new DataSourceTransactionManager(ds)), "public", "vector_store", true);
        store.afterPropertiesSet();
        service = new IngestionService(root, new PdfLoader(10), new ColumnAwarePdfReader(), new BlockParser(),
                new StructureAwareChunker(200, 30, 20), store, "fake", Clock.systemUTC());
    }

    private int rows() {
        return jdbc.sql("SELECT COUNT(*) FROM public.vector_store").query(Integer.class).single();
    }

    @Test
    void ingestsWithMetadataAndIsIdempotent() throws Exception {
        Path file = root.resolve("upt/internal_policy/reg.pdf");
        Files.createDirectories(file.getParent());
        Files.write(file, TestPdfs.regulation(3));

        IngestResult.Report first = service.ingestAll();
        int count = rows();
        IngestResult.Report second = service.ingestAll();

        assertThat(first.ingested()).isEqualTo(1);
        assertThat(count).isEqualTo(first.files().getFirst().chunks()).isPositive();
        assertThat(second.unchanged()).isEqualTo(1);
        assertThat(rows()).isEqualTo(count);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM public.vector_store WHERE metadata->>'tenant_id' = 'upt'"
                + " AND metadata->>'checksum' IS NOT NULL AND (metadata->>'chunk_index') IS NOT NULL")
                .query(Integer.class).single()).isEqualTo(count);
        assertThat(service.manifest()).singleElement().satisfies(m -> assertThat(m.chunkCount()).isEqualTo(count));
    }

    @Test
    void failureDuringEmbeddingStoresNothing() throws Exception {
        Path file = root.resolve("upt/internal_policy/reg.pdf");
        Files.createDirectories(file.getParent());
        Files.write(file, TestPdfs.regulation(3));
        embeddings.fail.set(true);

        IngestResult.Report report = service.ingestAll();

        assertThat(report.failed()).isEqualTo(1);
        assertThat(rows()).isZero();
        assertThat(service.manifest()).isEmpty();
    }

    private static final String DOC = "upt/internal_policy/reg.pdf";

    private Path writeDoc(byte[] pdf) throws Exception {
        Path file = root.resolve(DOC);
        Files.createDirectories(file.getParent());
        return Files.write(file, pdf);
    }

    /** Distinct checksums and row count of DOC, in one statement (one snapshot). */
    private int[] docState() {
        return jdbc.sql("SELECT COUNT(DISTINCT metadata->>'checksum') AS versions, COUNT(*) AS n"
                        + " FROM public.vector_store WHERE metadata->>'doc_id' = :docId")
                .param("docId", DOC).query((rs, n) -> new int[]{rs.getInt("versions"), rs.getInt("n")}).single();
    }

    private String docText() {
        return String.join("\n", jdbc.sql("SELECT content FROM public.vector_store WHERE metadata->>'doc_id' = :docId")
                .param("docId", DOC).query(String.class).list());
    }

    @Test
    void changedFileReplacesOldChunksAtomically() throws Exception {
        Path file = writeDoc(TestPdfs.table());
        int oldCount = service.ingestAll().files().getFirst().chunks();
        String oldChecksum = service.manifest().getFirst().checksum();
        Files.write(file, TestPdfs.regulation(3));

        IngestResult result = service.ingestAll().files().getFirst();

        assertThat(result.status()).isEqualTo(IngestResult.Status.UPDATED);
        assertThat(result.previousChunks()).isEqualTo(oldCount);
        assertThat(rows()).isEqualTo(result.chunks()).isGreaterThan(oldCount);
        assertThat(docState()[0]).isEqualTo(1);
        assertThat(docText()).doesNotContain("Retention periods").contains("Article 9");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM public.vector_store WHERE metadata->>'checksum' = :c"
                + " OR (metadata->>'version')::int <> 2").param("c", oldChecksum).query(Integer.class).single()).isZero();
        assertThat(service.manifest()).singleElement().satisfies(m -> {
            assertThat(m.version()).isEqualTo(2);
            assertThat(m.chunkCount()).isEqualTo(result.chunks());
        });
        // Embeddings were written for every new row.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM public.vector_store WHERE embedding IS NULL")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void failureDuringEmbeddingOfAnUpdateKeepsThePreviousVersion() throws Exception {
        assertFailedUpdateKeepsPreviousVersion(() -> embeddings.fail.set(true));
    }

    @Test
    void failureDuringInsertKeepsThePreviousVersion() throws Exception {
        // A vector of the wrong size is rejected by PostgreSQL after the old rows were deleted in the same
        // transaction: the rollback must bring them back.
        assertFailedUpdateKeepsPreviousVersion(() -> embeddings.wrongDimension.set(true));
    }

    private void assertFailedUpdateKeepsPreviousVersion(Runnable breakEmbeddings) throws Exception {
        Path file = writeDoc(TestPdfs.table());
        service.ingestAll();
        List<String> idsBefore = jdbc.sql("SELECT id::text FROM public.vector_store ORDER BY id")
                .query(String.class).list();
        var manifestBefore = service.manifest();
        Files.write(file, TestPdfs.regulation(3));
        breakEmbeddings.run();

        IngestResult result = service.ingestAll().files().getFirst();

        assertThat(result.status()).isEqualTo(IngestResult.Status.FAILED);
        assertThat(result.message()).contains("previous version 1 kept");
        assertThat(jdbc.sql("SELECT id::text FROM public.vector_store ORDER BY id").query(String.class).list())
                .isEqualTo(idsBefore);
        assertThat(docText()).contains("Retention periods");
        assertThat(service.manifest()).isEqualTo(manifestBefore);
    }

    @Test
    void queriesDuringAnUpdateNeverSeeAMixOrAnEmptyResult() throws Exception {
        Path file = writeDoc(TestPdfs.table());
        int oldCount = service.ingestAll().files().getFirst().chunks();
        Files.write(file, TestPdfs.regulation(4));
        // Slow every insert down so the replace transaction stays open long enough to be observed.
        jdbc.sql("""
                CREATE OR REPLACE FUNCTION slow_insert() RETURNS trigger AS $$
                BEGIN PERFORM pg_sleep(0.02); RETURN NEW; END $$ LANGUAGE plpgsql""").update();
        jdbc.sql("CREATE TRIGGER slow_insert BEFORE INSERT ON public.vector_store"
                + " FOR EACH ROW EXECUTE FUNCTION slow_insert()").update();

        AtomicBoolean done = new AtomicBoolean();
        List<int[]> observed = java.util.Collections.synchronizedList(new ArrayList<>());
        Thread reader = Thread.ofPlatform().start(() -> {
            while (!done.get()) {
                observed.add(docState());
            }
        });
        IngestResult result;
        try {
            result = service.ingestAll().files().getFirst();
        } finally {
            done.set(true);
            reader.join();
        }

        assertThat(result.status()).isEqualTo(IngestResult.Status.UPDATED);
        int newCount = result.chunks();
        assertThat(observed).hasSizeGreaterThan(5);
        assertThat(observed).allSatisfy(s -> {
            assertThat(s[0]).as("versions visible at once").isEqualTo(1);
            assertThat(s[1]).as("rows visible").isIn(oldCount, newCount);
        });
    }

    /** Deterministic embeddings from the text hash; can be told to fail or to return a wrong-sized vector. */
    static final class FakeEmbeddingModel implements EmbeddingModel {
        final AtomicBoolean fail = new AtomicBoolean();
        final AtomicBoolean wrongDimension = new AtomicBoolean();

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            if (fail.get()) {
                throw new IllegalStateException("embedding provider unavailable");
            }
            List<Embedding> out = new ArrayList<>();
            List<String> texts = request.getInstructions();
            for (int i = 0; i < texts.size(); i++) {
                float[] v = vector(texts.get(i));
                out.add(new Embedding(wrongDimension.get() ? java.util.Arrays.copyOf(v, DIMENSIONS + 1) : v, i));
            }
            return new EmbeddingResponse(out);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public int dimensions() {
            return DIMENSIONS;
        }

        private static float[] vector(String text) {
            float[] v = new float[DIMENSIONS];
            int h = text.hashCode();
            for (int i = 0; i < DIMENSIONS; i++) {
                v[i] = ((h >> i) & 1) == 0 ? 0.1f : 0.9f;
            }
            return v;
        }
    }
}
