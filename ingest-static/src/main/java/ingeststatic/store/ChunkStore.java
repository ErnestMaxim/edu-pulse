package ingeststatic.store;

import org.springframework.ai.document.Document;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Where chunks live. The checksum stored on the chunks is the source of truth for "already ingested".
 *
 * <p>Writing a document is two steps, so the slow part never runs inside a database transaction:
 * {@link #embed} computes the vectors and writes nothing; {@link #replace} then swaps the document's chunks in
 * one transaction. A failure in either step leaves the previously stored version untouched.
 */
public interface ChunkStore {

    /** What is stored for a document: its checksum, version and chunk count. */
    record StoredDocument(String docId, String checksum, int version, int chunkCount) {
    }

    /** One row of the ingestion manifest. */
    record ManifestEntry(String docId, String tenantId, String docCategory, String checksum, int version,
                         String embeddingModel, int chunkCount, Instant ingestedAt) {
    }

    /** A chunk with its embedding, ready to be written. */
    record EmbeddedChunk(Document document, float[] embedding) {
    }

    /** Outcome of {@link #replace}: how many chunks were removed and how many were written. */
    record Replacement(int oldChunks, int newChunks) {
    }

    Optional<StoredDocument> find(String docId);

    /** Computes the embeddings of the chunks. Slow, writes nothing, runs outside any transaction. */
    List<EmbeddedChunk> embed(List<Document> chunks);

    /**
     * Atomically replaces every stored chunk of {@code docId} with {@code chunks} and records the manifest entry.
     * Readers see either the old chunks or the new ones, never a mix or nothing.
     *
     * @param expectedChecksum checksum the stored chunks must still have, or {@code null} for a new document
     * @throws ConcurrentUpdateException if the stored version changed since it was read
     */
    Replacement replace(String docId, String expectedChecksum, List<EmbeddedChunk> chunks, ManifestEntry manifest);

    List<ManifestEntry> manifest();

    /** The stored version changed between {@link #find} and {@link #replace}; nothing was written. */
    class ConcurrentUpdateException extends RuntimeException {
        public ConcurrentUpdateException(String docId, String expected, String actual) {
            super("Document " + docId + " was changed by another update (expected checksum "
                    + (expected == null ? "none" : expected) + ", found " + (actual == null ? "none" : actual) + ")");
        }
    }
}
