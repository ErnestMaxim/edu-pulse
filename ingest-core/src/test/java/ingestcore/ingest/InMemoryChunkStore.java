package ingestcore.ingest;

import ingestcore.store.ChunkStore;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Test double with the same replace-all-chunks-of-a-document semantics as the pgvector store. */
public class InMemoryChunkStore implements ChunkStore {

    public final Map<String, Document> chunks = new LinkedHashMap<>();
    public final Map<String, ManifestEntry> manifest = new LinkedHashMap<>();
    public int embedCalls;
    public int replaceCalls;
    /** When set, the next {@link #embed} or {@link #replace} throws it instead of doing anything. */
    public RuntimeException failOnEmbed;
    public RuntimeException failOnReplace;

    @Override
    public Optional<StoredDocument> find(String docId) {
        List<Document> docs = chunksOf(docId);
        if (docs.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> m = docs.getFirst().getMetadata();
        return Optional.of(new StoredDocument(docId, (String) m.get(MetadataKeys.CHECKSUM),
                (Integer) m.get(MetadataKeys.VERSION), docs.size()));
    }

    @Override
    public List<EmbeddedChunk> embed(List<Document> docs) {
        embedCalls++;
        if (failOnEmbed != null) {
            throw failOnEmbed;
        }
        return docs.stream().map(d -> new EmbeddedChunk(d, new float[]{d.getText().length()})).toList();
    }

    @Override
    public Replacement replace(String docId, String expectedChecksum, List<EmbeddedChunk> docs, ManifestEntry entry) {
        replaceCalls++;
        if (failOnReplace != null) {
            throw failOnReplace;
        }
        String current = find(docId).map(StoredDocument::checksum).orElse(null);
        if (!Objects.equals(current, expectedChecksum)) {
            throw new ConcurrentUpdateException(docId, expectedChecksum, current);
        }
        List<Document> old = chunksOf(docId);
        old.forEach(d -> chunks.remove(d.getId()));
        docs.forEach(c -> chunks.put(c.document().getId(), c.document()));
        manifest.put(entry.docId(), entry);
        return new Replacement(old.size(), docs.size());
    }

    @Override
    public List<ManifestEntry> manifest() {
        return new ArrayList<>(manifest.values());
    }

    public List<Document> chunksOf(String docId) {
        return chunks.values().stream().filter(d -> docId.equals(d.getMetadata().get(MetadataKeys.DOC_ID))).toList();
    }
}
