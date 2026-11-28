package ingeststatic.store;

import ingeststatic.TestPdfs;
import ingeststatic.chunk.BlockParser;
import ingeststatic.chunk.StructureAwareChunker;
import ingeststatic.ingest.IngestResult;
import ingeststatic.ingest.IngestionService;
import ingeststatic.pdf.ColumnAwarePdfReader;
import ingeststatic.pdf.PdfLoader;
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
        PgChunkStore store = new PgChunkStore(vectorStore, jdbc,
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

    /** Deterministic embeddings from the text hash; can be told to fail. */
    static final class FakeEmbeddingModel implements EmbeddingModel {
        final AtomicBoolean fail = new AtomicBoolean();

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            if (fail.get()) {
                throw new IllegalStateException("embedding provider unavailable");
            }
            List<Embedding> out = new ArrayList<>();
            List<String> texts = request.getInstructions();
            for (int i = 0; i < texts.size(); i++) {
                out.add(new Embedding(vector(texts.get(i)), i));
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
