package retrievalpre.search;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.QueryNormalizer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Filters against a real pgvector database. Skipped when Docker is not available. */
@Testcontainers(disabledWithoutDocker = true)
class SearchFilterIntegrationTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withInitScript("init-extensions.sql");

    private static final int DIMENSIONS = 8;

    private SearchService service;

    @BeforeEach
    void setUp() {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP TABLE IF EXISTS public.vector_store");
        PgVectorStore store = PgVectorStore.builder(jdbc, new FakeEmbeddingModel())
                .dimensions(DIMENSIONS).initializeSchema(true).build();
        store.afterPropertiesSet();
        store.add(List.of(
                chunk("shared-en", "_shared", "en", 1, "esg.pdf"),
                chunk("upt-ro", "upt", "ro", 2, "d'examen.pdf"),
                chunk("upt-en", "upt", "en", 9, "audit.pdf"),
                chunk("other-ro", "other", "ro", 2, "secret.pdf")));

        MetadataFilterParser parser = new MetadataFilterParser(
                List.of("source", "language", "page"), List.of("eq", "ne", "in", "lte", "gt"));
        service = new SearchService(store, new QueryNormalizer(true, true, 200), parser, 10, 0.0);
    }

    private static Document chunk(String name, String tenant, String language, int page, String source) {
        return new Document("text of " + name, Map.of("name", name, "tenant_id", tenant, "language", language,
                "page", page, "source", source, "is_latest", true));
    }

    private List<Object> names(String tenant, String... filters) {
        return service.search("exams", tenant, Arrays.asList(filters)).results().stream()
                .map(hit -> hit.metadata().get("name"))
                .toList();
    }

    @Test
    void withoutAFilterReturnsTheTenantAndSharedDocuments() {
        assertThat(names("upt")).containsExactlyInAnyOrder("shared-en", "upt-ro", "upt-en");
        assertThat(names(null)).containsExactly("shared-en");
    }

    @Test
    void combinesAndWithOr() {
        assertThat(names("upt", "language:eq:ro|page:gt:5")).containsExactlyInAnyOrder("upt-ro", "upt-en");
        assertThat(names("upt", "language:eq:en", "page:lte:5|source:eq:audit.pdf"))
                .containsExactlyInAnyOrder("shared-en", "upt-en");
        assertThat(names("upt", "page:in:1,9")).containsExactlyInAnyOrder("shared-en", "upt-en");
        assertThat(names("upt", "language:ne:en")).containsExactly("upt-ro");
    }

    @Test
    void aFilterCannotReachAnotherTenant() {
        assertThat(names("upt", "source:eq:secret.pdf")).isEmpty();
        assertThat(names("upt", "source:eq:x\" \\|\\| $.tenant_id == \"other")).isEmpty();
    }

    @Test
    void quotesInAValueAreSearchedLiterally() {
        assertThat(names("upt", "source:eq:d'examen.pdf")).containsExactly("upt-ro");
    }

    /** Deterministic embeddings from the text hash. */
    static final class FakeEmbeddingModel implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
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
