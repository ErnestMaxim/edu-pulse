package retrievalpost.stitch;

import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Neighbors from the pgvector table that ingestion writes. */
public class PgChunkSource implements ChunkSource {

    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]{0,62}");

    private final JdbcClient jdbc;
    private final String sql;

    public PgChunkSource(JdbcClient jdbc, String schema, String table) {
        if (!IDENTIFIER.matcher(schema).matches() || !IDENTIFIER.matcher(table).matches()) {
            throw new IllegalArgumentException("Invalid vector store schema/table name: " + schema + "." + table);
        }
        this.jdbc = jdbc;
        this.sql = "SELECT (metadata->>'chunk_index')::int AS chunk_index, content FROM " + schema + "." + table
                + " WHERE metadata->>'doc_id' = :docId AND metadata->>'tenant_id' = :tenantId"
                + " AND (metadata->>'version')::int = :version AND (metadata->>'chunk_index')::int IN (:indexes)";
    }

    @Override
    public Map<Integer, String> fetch(DocumentVersion document, Collection<Integer> indexes) {
        Map<Integer, String> found = new HashMap<>();
        if (indexes.isEmpty()) {
            return found;
        }
        jdbc.sql(sql)
                .param("docId", document.docId())
                .param("tenantId", document.tenantId())
                .param("version", document.version())
                .param("indexes", indexes)
                .query(rs -> {
                    found.put(rs.getInt("chunk_index"), rs.getString("content"));
                });
        return found;
    }
}
