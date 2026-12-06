package retrievalpre.search;

import java.util.List;
import java.util.Map;

/**
 * @param original   the question as sent
 * @param normalized the text that was embedded
 * @param tenant     whose documents were searched, besides the shared ones
 * @param filter     the validated filter in readable form, or null if none was given
 */
public record SearchResponse(String original, String normalized, String tenant, String filter, List<Hit> results) {

    public record Hit(String id, Double score, String text, Map<String, Object> metadata) {
    }
}
