package retrievalpost.stitch;

/** Removes the text that the chunker repeats at the start of the next chunk (S1-T1). */
final class Overlap {

    /** Shorter matches are taken as coincidence, not as chunking overlap. */
    private static final int MIN_CHARS = 12;

    private Overlap() {
    }

    /** Length of the longest suffix of {@code previous}, starting at a word, that {@code next} starts with. */
    static int length(String previous, String next) {
        for (int len = Math.min(previous.length(), next.length()); len >= MIN_CHARS; len--) {
            int start = previous.length() - len;
            if ((start == 0 || Character.isWhitespace(previous.charAt(start - 1)))
                    && previous.regionMatches(start, next, 0, len)) {
                return len;
            }
        }
        return 0;
    }
}
