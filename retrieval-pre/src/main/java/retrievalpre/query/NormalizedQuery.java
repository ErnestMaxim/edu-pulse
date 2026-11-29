package retrievalpre.query;

/**
 * @param original   the question exactly as the user sent it
 * @param normalized the text to embed and search with
 */
public record NormalizedQuery(String original, String normalized) {
}
