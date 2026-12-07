package ingestcore.ingest;

import java.util.Locale;
import java.util.Set;

/** Tells Romanian from English by counting diacritics and common function words. Good enough for metadata. */
public final class LanguageDetector {

    private static final Set<String> RO = Set.of("și", "si", "în", "pentru", "care", "este", "sau", "din", "cu",
            "privind", "prezentul", "conform", "universității", "studenților", "nu", "pe", "la", "ale");
    private static final Set<String> EN = Set.of("the", "and", "of", "to", "shall", "is", "or", "for", "with",
            "this", "that", "be", "by", "are", "on", "which", "an", "as");

    private LanguageDetector() {
    }

    public static String detect(String text) {
        String sample = text.length() > 20_000 ? text.substring(0, 20_000) : text;
        int ro = 0;
        int en = 0;
        for (String word : sample.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (RO.contains(word)) {
                ro++;
            } else if (EN.contains(word)) {
                en++;
            }
        }
        for (int i = 0; i < sample.length(); i++) {
            switch (sample.charAt(i)) {
                case 'ă', 'â', 'î', 'ș', 'ş', 'ț', 'ţ', 'Ă', 'Â', 'Î', 'Ș', 'Ş', 'Ț', 'Ţ' -> ro++;
                default -> { }
            }
        }
        return ro > en ? "ro" : "en";
    }
}
