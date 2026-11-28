package ingeststatic.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Chunks in Spring AI's pgvector table, plus an {@code ingest_manifest} table.
 *
 * <p>{@link #save} runs inside one database transaction: {@code PgVectorStore.add} computes the embeddings
 * first and then batch-inserts, and the manifest row is written in the same transaction. A failure while
 * embedding or inserting leaves nothing behind, so the checksum on stored chunks always means the document
 * was stored completely. (S1-T2 moves the embedding call outside the transaction.)
 */
public class PgChunkStore implements ChunkStore, InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(PgChunkStore.class);
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,62}");

    private final VectorStore vectorStore;
    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final String table;
    private final boolean manifestEnabled;

    public PgChunkStore(VectorStore vectorStore, JdbcClient jdbc, TransactionTemplate tx, String schema,
                        String table, boolean manifestEnabled) {
        if (!IDENTIFIER.matcher(schema).matches() || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid vector store schema/table name: " + schema + "." + table);
        }
        this.vectorStore = vectorStore;
        this.jdbc = jdbc;
        this.tx = tx;
        this.table = schema + "." + table;
        this.manifestEnabled = manifestEnabled;
    }

    @Override
    public void afterPropertiesSet() {
        // Lookup by doc_id happens on every ingestion run.
        jdbc.sql("CREATE INDEX IF NOT EXISTS " + table.replace('.', '_') + "_doc_id_idx ON " + table
                + " ((metadata->>'doc_id'))").update();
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

    @Override
    public Optional<StoredDocument> find(String docId) {
        return jdbc.sql("SELECT metadata->>'checksum' AS checksum, MAX((metadata->>'version')::int) AS version,"
                        + " COUNT(*) AS chunks FROM " + table + " WHERE metadata->>'doc_id' = :docId"
                        + " GROUP BY metadata->>'checksum' ORDER BY version DESC LIMIT 1")
                .param("docId", docId)
                .query((rs, n) -> new StoredDocument(docId, rs.getString("checksum"), rs.getInt("version"),
                        rs.getInt("chunks")))
                .optional();
    }

    @Override
    public void save(List<Document> chunks, ManifestEntry m) {
        tx.executeWithoutResult(status -> {
            vectorStore.add(chunks);
            if (manifestEnabled) {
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
        });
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
