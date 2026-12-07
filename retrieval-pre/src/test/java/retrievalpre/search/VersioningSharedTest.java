package retrievalpre.search;

import ingestcore.ingest.MetadataKeys;
import ingestcore.store.ChunkStore.ConcurrentUpdateException;
import ingestcore.store.ChunkStore.EmbeddedChunk;
import ingestcore.store.ChunkStore.ManifestEntry;
import ingestcore.store.ChunkStore.NewVersion;
import ingestcore.store.PgChunkStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.QueryNormalizer;
import retrievalpre.search.SearchFilterIntegrationTest.FakeEmbeddingModel;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S2-T2 shared test between ingestion and retrieval: versions are written with ingest-core's {@link PgChunkStore}
 * (as ingest-dynamic does) and read back with retrieval-pre's {@link SearchService} (as {@code /search} does).
 * Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class VersioningSharedTest {

    @Container
    static final PostgreSQLContainer PG = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withInitScript("init-extensions.sql");

    private static final int DIMENSIONS = 8;
    private static final String DOC = "https://example.org/rules";
    private static final String V1_TEXT = "Exams are held in June.";
    private static final String V2_TEXT = "Exams are held in September.";
    private static final Instant T1 = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant T2 = Instant.parse("2026-12-07T10:00:00Z");

    private JdbcTemplate jdbcTemplate;
    private JdbcClient jdbc;
    private PgVectorStore vectorStore;
    private PgChunkStore chunks;
    private SearchService search;

    @BeforeEach
    void setUp() {
        var ds = new PGSimpleDataSource();
        ds.setUrl(PG.getJdbcUrl());
        ds.setUser(PG.getUsername());
        ds.setPassword(PG.getPassword());
        jdbcTemplate = new JdbcTemplate(ds);
        jdbcTemplate.execute("DROP TABLE IF EXISTS public.vector_store");
        jdbc = JdbcClient.create(jdbcTemplate);
        FakeEmbeddingModel embeddings = new FakeEmbeddingModel();
        vectorStore = PgVectorStore.builder(jdbcTemplate, embeddings)
                .dimensions(DIMENSIONS).initializeSchema(true).build();
        vectorStore.afterPropertiesSet();
        chunks = new PgChunkStore(embeddings, jdbcTemplate,
                new TransactionTemplate(new DataSourceTransactionManager(ds)), "public", "vector_store", false);
        chunks.afterPropertiesSet();

        MetadataFilterParser parser = new MetadataFilterParser(
                List.of("doc_id", "version", "is_latest"), List.of("eq", "ne", "gte"));
        search = new SearchService(vectorStore, new QueryNormalizer(true, true, 200), parser, 10, 0.0);
    }

    private static String checksum(String text) {
        return Integer.toHexString(text.hashCode());
    }

    /** One chunk of {@link #DOC} with the metadata ingest-dynamic writes. */
    private static Document chunk(int version, String text, Instant at) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(MetadataKeys.DOC_ID, DOC);
        m.put(MetadataKeys.VERSION, version);
        m.put(MetadataKeys.CHECKSUM, checksum(text));
        m.put(MetadataKeys.TENANT_ID, "_shared");
        m.put(MetadataKeys.CHUNK_INDEX, 0);
        m.put(MetadataKeys.INGESTED_AT, at.toString());
        m.put(MetadataKeys.IS_LATEST, true);
        m.put(MetadataKeys.VALID_FROM, at.toString());
        return new Document(UUID.randomUUID().toString(), text, m);
    }

    private NewVersion addVersion(int version, String text, String previousText, Instant at) {
        List<EmbeddedChunk> embedded = chunks.embed(List.of(chunk(version, text, at)));
        return chunks.addVersion(DOC, previousText == null ? null : checksum(previousText), embedded,
                new ManifestEntry(DOC, "_shared", "EXTERNAL_REGULATION", checksum(text), version, "fake", 1, at));
    }

    private List<String> texts(String version, String... filters) {
        return search.search("exams", null, Arrays.asList(filters), null, version).results().stream()
                .map(SearchResponse.Hit::text)
                .toList();
    }

    @Test
    void defaultQueryReturnsOnlyTheLatestVersionAndAnExplicitVersionReturnsTheOlderOne() {
        addVersion(1, V1_TEXT, null, T1);

        NewVersion second = addVersion(2, V2_TEXT, V1_TEXT, T2);

        assertThat(second.supersededChunks()).isEqualTo(1);
        assertThat(texts(null)).containsExactly(V2_TEXT);
        assertThat(texts("1")).containsExactly(V1_TEXT);
        assertThat(texts("2")).containsExactly(V2_TEXT);
        // The same through the filter, which turns the latest default off.
        assertThat(texts(null, "version:eq:1")).containsExactly(V1_TEXT);
        assertThat(texts(null, "is_latest:eq:false")).containsExactly(V1_TEXT);
        assertThat(texts(null, "doc_id:eq:" + DOC, "version:gte:1")).containsExactlyInAnyOrder(V1_TEXT, V2_TEXT);
        assertThat(search.search("exams", null, null, null, null).versions()).isEqualTo("latest");
    }

    @Test
    void theOldVersionIsKeptAsNotLatestWithItsValidityWindow() {
        addVersion(1, V1_TEXT, null, T1);
        addVersion(2, V2_TEXT, V1_TEXT, T2);

        List<Map<String, Object>> rows = jdbc.sql("SELECT (metadata->>'version')::int AS version,"
                        + " metadata->>'is_latest' AS is_latest, metadata->>'valid_from' AS valid_from,"
                        + " metadata->>'valid_to' AS valid_to FROM public.vector_store ORDER BY 1")
                .query().listOfRows();

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("version", 1).containsEntry("is_latest", "false")
                .containsEntry("valid_from", T1.toString()).containsEntry("valid_to", T2.toString());
        assertThat(rows.get(1)).containsEntry("version", 2).containsEntry("is_latest", "true")
                .containsEntry("valid_from", T2.toString()).containsEntry("valid_to", null);
        assertThat(chunks.find(DOC)).hasValueSatisfying(d -> {
            assertThat(d.version()).isEqualTo(2);
            assertThat(d.checksum()).isEqualTo(checksum(V2_TEXT));
            assertThat(d.chunkCount()).isEqualTo(1);
        });
    }

    @Test
    void aFailedInsertLeavesVersionOneLatest() {
        addVersion(1, V1_TEXT, null, T1);
        // A vector of the wrong size is rejected by PostgreSQL after v1 was flipped in the same transaction.
        List<EmbeddedChunk> broken = List.of(new EmbeddedChunk(chunk(2, V2_TEXT, T2), new float[DIMENSIONS + 1]));

        assertThatThrownBy(() -> chunks.addVersion(DOC, checksum(V1_TEXT), broken,
                new ManifestEntry(DOC, "_shared", "EXTERNAL_REGULATION", checksum(V2_TEXT), 2, "fake", 1, T2)))
                .isNotInstanceOf(ConcurrentUpdateException.class);

        assertThat(texts(null)).containsExactly(V1_TEXT);
        assertThat(jdbc.sql("SELECT metadata->>'is_latest' FROM public.vector_store").query(String.class).list())
                .containsExactly("true");
        assertThat(chunks.find(DOC)).hasValueSatisfying(d -> assertThat(d.version()).isEqualTo(1));
    }

    @Test
    void aStaleWriterIsRejectedAndChangesNothing() {
        addVersion(1, V1_TEXT, null, T1);
        addVersion(2, V2_TEXT, V1_TEXT, T2);

        // Read v1, then someone else wrote v2: the late writer must not add a second "latest".
        assertThatThrownBy(() -> addVersion(2, "Exams are cancelled.", V1_TEXT, T2))
                .isInstanceOf(ConcurrentUpdateException.class);

        assertThat(texts(null)).containsExactly(V2_TEXT);
    }

    @Test
    void chunksWrittenBeforeVersioningAreMarkedLatestAndStayVisible() {
        // A static chunk as stored before S2-T2: no is_latest, no valid_from.
        vectorStore.add(List.of(new Document("Static exam rules.", Map.of(MetadataKeys.DOC_ID, "upt/reg.pdf",
                MetadataKeys.TENANT_ID, "_shared", MetadataKeys.VERSION, 1,
                MetadataKeys.INGESTED_AT, T1.toString()))));
        assertThat(texts(null)).isEmpty();

        chunks.afterPropertiesSet();

        assertThat(texts(null)).containsExactly("Static exam rules.");
        assertThat(jdbc.sql("SELECT metadata->>'valid_from' FROM public.vector_store").query(String.class).single())
                .isEqualTo(T1.toString());
        assertThat(chunks.backfillVersionFields()).isZero();
    }
}
