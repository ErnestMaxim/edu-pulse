package retrievalpost.retrieval;

import java.util.List;
import java.util.Map;

/**
 * The answer of retrieval-pre's {@code /search}.
 *
 * @param versions which document versions were searched: {@code latest}, {@code version N} or {@code as filtered}
 */
public record Candidates(String original, String normalized, String tenant, String filter, String versions,
                         List<Hit> results) {

    public record Hit(String id, Double score, String text, Map<String, Object> metadata) {
    }
}
