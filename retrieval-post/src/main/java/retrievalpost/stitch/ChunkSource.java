package retrievalpost.stitch;

import java.util.Collection;
import java.util.Map;

/** Reads stored chunks by position, to find the neighbors of a hit (S4-T2). */
public interface ChunkSource {

    /**
     * @return text by {@code chunk_index}, only for the indexes that exist in this document version
     */
    Map<Integer, String> fetch(DocumentVersion document, Collection<Integer> indexes);

    /** Stitching never crosses this boundary. */
    record DocumentVersion(String docId, String tenantId, int version) {
    }
}
