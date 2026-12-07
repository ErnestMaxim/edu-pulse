package ingestcore.store;

import com.pgvector.PGvector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Chunks in Spring AI's pgvector table ({@code id uuid, content text, metadata json, embedding vector}), plus an
 * {@code ingest_manifest} table.
 *
 * <p>{@code PgVectorStore.add} always embeds and inserts in one call, so this store writes the rows itself:
 * {@link #embed} calls the embedding model outside any transaction, and {@link #replace} then deletes the old
 * chunks and inserts the new ones in a single transaction. PostgreSQL makes the delete and the inserts visible
 * together at commit, so a concurrent query sees either the complete old version or the complete new one.
 * {@link #addVersion} works the same way but keeps the old chunks, flipping their {@code is_latest} to
 * {@code false} in the same transaction as the insert. The table and its vector index are still created by
 * {@code PgVectorStore}.
 *
 * <p>On start-up, chunks written before S2-T2 get {@code is_latest=true} and {@code valid_from} (their
 * {@code ingested_at}), so the retrieval default "latest only" keeps returning them.
 */
public class PgChunkStore implements ChunkStore, InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(PgChunkStore.class);
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,62}");
    /** Chunks of the current version; chunks without the field predate S2-T2 and are current. */
    private static final String LATEST = "COALESCE(metadata->>'is_latest', 'true') = 'true'";

    private final EmbeddingModel embeddingModel;
    private final BatchingStrategy batching = new TokenCountBatchingStrategy();
    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final JsonMapper json = JsonMapper.builder().build();
    private final String table;
    private final boolean manifestEnabled;

    public PgChunkStore(EmbeddingModel embeddingModel, JdbcTemplate jdbcTemplate, TransactionTemplate tx,
                        String schema, String table, boolean manifestEnabled) {
        if (!IDENTIFIER.matcher(schema).matches() || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid vector store schema/table name: " + schema + "." + table);
        }
        this.embeddingModel = embeddingModel;
        this.jdbcTemplate = jdbcTemplate;
        this.jdbc = JdbcClient.create(jdbcTemplate);
        this.tx = tx;
        this.table = schema + "." + table;
        this.manifestEnabled = manifestEnabled;
    }

    @Override
    public void afterPropertiesSet() {
        // Lookup by doc_id happens on every ingestion run, and replace deletes by doc_id.
        jdbc.sql("CREATE INDEX IF NOT EXISTS " + table.replace('.', '_') + "_doc_id_idx ON " + table
                + " ((metadata->>'doc_id'))").update();
        backfillVersionFields();
        if (manifestEnabled) {
            jdbc.sql("""
                    CREATE TABLE IF NOT EXISTS ingest_manifest (
                        doc_id          text PRIMARY KEY,
                        tenant_id       text        NOT NULL,
                        doc_category    text        NOT NULL,
                        checksum        text        NOT NULL,
                        version         integer     NOT NULL,
                        embedding_model text        NOT NULL,
                        chunk_count     integer     NOT NULL,
                        ingested_at     timestamptz NOT NULL
                    )""").update();
        }
        log.info("Chunk store ready (table {}, manifest {})", table, manifestEnabled ? "on" : "off");
    }

    /**
     * Gives chunks written before S2-T2 {@code is_latest=true} and {@code valid_from = ingested_at}. Idempotent:
     * only rows without {@code is_latest} are touched, so after the first run it changes nothing.
     */
    public int backfillVersionFields() {
        int updated = jdbc.sql("UPDATE " + table + " SET metadata = (metadata::jsonb"
                        + " || jsonb_build_object('is_latest', true, 'valid_from', metadata::jsonb->'ingested_at'))::json"
                        + " WHERE metadata->>'is_latest' IS NULL")
                .update();
        if (updated > 0) {
            log.info("Marked {} chunks written before versioning as latest", updated);
        }
        return updated;
    }

    @Override
    public Optional<StoredDocument> find(String docId) {
        return jdbc.sql("SELECT metadata->>'checksum' AS checksum, MAX((metadata->>'version')::int) AS version,"
                        + " COUNT(*) AS chunks FROM " + table + " WHERE metadata->>'doc_id' = :docId AND " + LATEST
                        + " GROUP BY metadata->>'checksum' ORDER BY version DESC LIMIT 1")
                .param("docId", docId)
                .query((rs, n) -> new StoredDocument(docId, rs.getString("checksum"), rs.getInt("version"),
                        rs.getInt("chunks")))
                .optional();
    }

    @Override
    public List<EmbeddedChunk> embed(List<Document> chunks) {
        List<float[]> vectors = embeddingModel.embed(chunks, EmbeddingOptions.builder().build(), batching);
        if (vectors.size() != chunks.size()) {
            throw new IllegalStateException("Embedding model returned " + vectors.size() + " vectors for "
                    + chunks.size() + " chunks");
        }
        List<EmbeddedChunk> out = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            out.add(new EmbeddedChunk(chunks.get(i), vectors.get(i)));
        }
        return out;
    }

    @Override
    public Replacement replace(String docId, String expectedChecksum, List<EmbeddedChunk> chunks, ManifestEntry m) {
        return tx.execute(status -> {
            lockAndCheck(docId, expectedChecksum);
            int deleted = jdbc.sql("DELETE FROM " + table + " WHERE metadata->>'doc_id' = :docId")
                    .param("docId", docId).update();
            insert(chunks);
            if (manifestEnabled) {
                upsertManifest(m);
            }
            return new Replacement(deleted, chunks.size());
        });
    }

    @Override
    public NewVersion addVersion(String docId, String expectedChecksum, List<EmbeddedChunk> chunks, ManifestEntry m) {
        return tx.execute(status -> {
            lockAndCheck(docId, expectedChecksum);
            int superseded = jdbc.sql("UPDATE " + table + " SET metadata = (metadata::jsonb"
                            + " || jsonb_build_object('is_latest', false, 'valid_to', CAST(:validTo AS text)))::json"
                            + " WHERE metadata->>'doc_id' = :docId AND " + LATEST)
                    .param("docId", docId).param("validTo", m.ingestedAt().toString()).update();
            insert(chunks);
            if (manifestEnabled) {
                upsertManifest(m);
            }
            return new NewVersion(superseded, chunks.size());
        });
    }

    /** Inside the write transaction: serializes writers of the document and checks nobody changed it meanwhile. */
    private void lockAndCheck(String docId, String expectedChecksum) {
        // Serializes writers of the same document (also across service instances); released at commit.
        jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtext(:docId))").param("docId", docId)
                .query(Integer.class).single();
        String current = find(docId).map(StoredDocument::checksum).orElse(null);
        if (!Objects.equals(current, expectedChecksum)) {
            throw new ConcurrentUpdateException(docId, expectedChecksum, current);
        }
    }

    private void insert(List<EmbeddedChunk> chunks) {
        jdbcTemplate.batchUpdate("INSERT INTO " + table + " (id, content, metadata, embedding)"
                + " VALUES (?, ?, ?::json, ?)", chunks, 500, (ps, c) -> {
                    ps.setObject(1, UUID.fromString(c.document().getId()));
                    ps.setString(2, c.document().getText());
                    ps.setString(3, json.writeValueAsString(c.document().getMetadata()));
                    ps.setObject(4, new PGvector(c.embedding()));
                });
    }

    private void upsertManifest(ManifestEntry m) {
        jdbc.sql("""
                INSERT INTO ingest_manifest (doc_id, tenant_id, doc_category, checksum, version,
                                             embedding_model, chunk_count, ingested_at)
                VALUES (:docId, :tenant, :category, :checksum, :version, :model, :count, :at)
                ON CONFLICT (doc_id) DO UPDATE SET tenant_id = EXCLUDED.tenant_id,
                    doc_category = EXCLUDED.doc_category, checksum = EXCLUDED.checksum,
                    version = EXCLUDED.version, embedding_model = EXCLUDED.embedding_model,
                    chunk_count = EXCLUDED.chunk_count, ingested_at = EXCLUDED.ingested_at""")
                .param("docId", m.docId()).param("tenant", m.tenantId()).param("category", m.docCategory())
                .param("checksum", m.checksum()).param("version", m.version())
                .param("model", m.embeddingModel()).param("count", m.chunkCount())
                .param("at", Timestamp.from(m.ingestedAt()))
                .update();
    }

    @Override
    public List<ManifestEntry> manifest() {
        if (!manifestEnabled) {
            return List.of();
        }
        return jdbc.sql("SELECT * FROM ingest_manifest ORDER BY doc_id")
                .query((rs, n) -> new ManifestEntry(rs.getString("doc_id"), rs.getString("tenant_id"),
                        rs.getString("doc_category"), rs.getString("checksum"), rs.getInt("version"),
                        rs.getString("embedding_model"), rs.getInt("chunk_count"),
                        rs.getTimestamp("ingested_at").toInstant()))
                .list();
    }
}
