package ingeststatic.ingest;

import ingeststatic.store.ChunkStore;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Test double: stores documents by id, like the pgvector upsert. */
class InMemoryChunkStore implements ChunkStore {

    final Map<String, Document> chunks = new LinkedHashMap<>();
    final Map<String, ManifestEntry> manifest = new LinkedHashMap<>();
    int saveCalls;

    @Override
    public Optional<StoredDocument> find(String docId) {
        List<Document> docs = chunks.values().stream()
                .filter(d -> docId.equals(d.getMetadata().get(MetadataKeys.DOC_ID))).toList();
        if (docs.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> m = docs.getFirst().getMetadata();
        return Optional.of(new StoredDocument(docId, (String) m.get(MetadataKeys.CHECKSUM),
                (Integer) m.get(MetadataKeys.VERSION), docs.size()));
    }

    @Override
    public void save(List<Document> docs, ManifestEntry entry) {
        saveCalls++;
        docs.forEach(d -> chunks.put(d.getId(), d));
        manifest.put(entry.docId(), entry);
    }

    @Override
    public List<ManifestEntry> manifest() {
        return new ArrayList<>(manifest.values());
    }
}
