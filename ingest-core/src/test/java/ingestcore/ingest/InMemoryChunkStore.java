package ingestcore.ingest;

import ingestcore.store.ChunkStore;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Test double with the same semantics as the pgvector store: {@link #replace} swaps all chunks of a document,
 * {@link #addVersion} keeps them marked {@code is_latest=false}, and a chunk id can be stored only once.
 */
public class InMemoryChunkStore implements ChunkStore {

    public final Map<String, Document> chunks = new LinkedHashMap<>();
    public final Map<String, ManifestEntry> manifest = new LinkedHashMap<>();
    public int embedCalls;
    public int replaceCalls;
    public int addVersionCalls;
    /** When set, the next {@link #embed} or write ({@link #replace}, {@link #addVersion}) throws it instead. */
    public RuntimeException failOnEmbed;
    public RuntimeException failOnReplace;

    @Override
    public Optional<StoredDocument> find(String docId) {
        List<Document> docs = latestOf(docId);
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
        check(docId, expectedChecksum);
        List<Document> old = chunksOf(docId);
        old.forEach(d -> chunks.remove(d.getId()));
        docs.forEach(c -> chunks.put(c.document().getId(), c.document()));
        manifest.put(entry.docId(), entry);
        return new Replacement(old.size(), docs.size());
    }

    @Override
    public NewVersion addVersion(String docId, String expectedChecksum, List<EmbeddedChunk> docs,
                                 ManifestEntry entry) {
        addVersionCalls++;
        check(docId, expectedChecksum);
        for (EmbeddedChunk c : docs) {
            if (chunks.containsKey(c.document().getId())) {
                throw new IllegalStateException("duplicate key value violates unique constraint: "
                        + c.document().getId());
            }
        }
        List<Document> old = latestOf(docId);
        for (Document d : old) {
            Map<String, Object> m = new LinkedHashMap<>(d.getMetadata());
            m.put(MetadataKeys.IS_LATEST, false);
            m.put(MetadataKeys.VALID_TO, entry.ingestedAt().toString());
            chunks.put(d.getId(), new Document(d.getId(), d.getText(), m));
        }
        docs.forEach(c -> chunks.put(c.document().getId(), c.document()));
        manifest.put(entry.docId(), entry);
        return new NewVersion(old.size(), docs.size());
    }

    private void check(String docId, String expectedChecksum) {
        if (failOnReplace != null) {
            throw failOnReplace;
        }
        String current = find(docId).map(StoredDocument::checksum).orElse(null);
        if (!Objects.equals(current, expectedChecksum)) {
            throw new ConcurrentUpdateException(docId, expectedChecksum, current);
        }
    }

    @Override
    public List<ManifestEntry> manifest() {
        return new ArrayList<>(manifest.values());
    }

    /** Every stored chunk of the document, all versions. */
    public List<Document> chunksOf(String docId) {
        return chunks.values().stream().filter(d -> docId.equals(d.getMetadata().get(MetadataKeys.DOC_ID))).toList();
    }

    /** The chunks of the latest version ({@code is_latest} true or absent). */
    public List<Document> latestOf(String docId) {
        return chunksOf(docId).stream()
                .filter(d -> !Boolean.FALSE.equals(d.getMetadata().get(MetadataKeys.IS_LATEST)))
                .toList();
    }

    /** The chunks of one version, latest or not. */
    public List<Document> versionOf(String docId, int version) {
        return chunksOf(docId).stream()
                .filter(d -> Integer.valueOf(version).equals(d.getMetadata().get(MetadataKeys.VERSION)))
                .toList();
    }
}
