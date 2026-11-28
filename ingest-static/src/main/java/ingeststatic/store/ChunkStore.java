package ingeststatic.store;

import org.springframework.ai.document.Document;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Where chunks live. The checksum stored on the chunks is the source of truth for "already ingested". */
public interface ChunkStore {

    /** What is stored for a document: its checksum, version and chunk count. */
    record StoredDocument(String docId, String checksum, int version, int chunkCount) {
    }

    /** One row of the ingestion manifest. */
    record ManifestEntry(String docId, String tenantId, String docCategory, String checksum, int version,
                         String embeddingModel, int chunkCount, Instant ingestedAt) {
    }

    Optional<StoredDocument> find(String docId);

    /** Embeds and stores all chunks of one document and records the manifest entry, all or nothing. */
    void save(List<Document> chunks, ManifestEntry manifest);

    List<ManifestEntry> manifest();
}
