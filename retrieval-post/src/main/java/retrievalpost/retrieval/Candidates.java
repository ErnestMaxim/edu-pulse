package retrievalpost.retrieval;

import java.util.List;
import java.util.Map;

/** The answer of retrieval-pre's {@code /search}. */
public record Candidates(String original, String normalized, String tenant, String filter, List<Hit> results) {

    public record Hit(String id, Double score, String text, Map<String, Object> metadata) {
    }
}
