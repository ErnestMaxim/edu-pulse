package retrievalpre.query;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleans a user question before it is embedded (S3-T2). The rules run in a fixed order:
 *
 * <ol>
 *   <li>{@code remove-invisible}: drops control and format characters, such as zero-width spaces.</li>
 *   <li>{@code unicode-nfc}: composes accented letters, so both encodings of "ă" match.</li>
 *   <li>{@code collapse-whitespace}: any run of white space becomes one space, ends trimmed.</li>
 *   <li>{@code strip-polite-prefixes} (optional): removes English and Romanian openers, also stacked ones.</li>
 *   <li>{@code trim-question-marks} (optional): removes trailing question marks.</li>
 * </ol>
 *
 * <p>Normalizing twice gives the same result as normalizing once. A rule that would leave nothing to
 * search for is not applied.
 *
 * <p><b>ReDoS safety:</b> the input length is capped, every pattern is compiled once, no pattern repeats a
 * group that itself contains a repetition, and repetitions use possessive quantifiers. The prefix rule only
 * matches at the current start position, and the suffix rule only starts matching at the first character
 * of a trailing run, so neither one rescans a long run from each of its positions.
 */
public final class QueryNormalizer {

    private static final Logger log = LoggerFactory.getLogger(QueryNormalizer.class);

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    // Tabs and line breaks are left for the white space rule.
    private static final Pattern INVISIBLE =
            Pattern.compile("[[\\p{Cc}\\p{Cf}]&&[^\\t\\n\\x0B\\f\\r\\x85]]++");

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\p{Z}\\x85]++");

    // Romanian letters, accepted with or without diacritics (comma-below and cedilla forms).
    private static final String A = "[aăâ]";
    private static final String I = "[iî]";
    private static final String S = "[sșş]";
    private static final String T = "[tțţ]";

    // What may follow a prefix: spaces or punctuation, optionally a spaced dash.
    private static final String SEPARATOR = "(?=[ ,:;!.])[ ,:;!.]++(?:[-–—] )?+";

    // A greeting needs punctuation, so that "Bună practică în evaluare" is left alone.
    private static final String GREETING_SEPARATOR = "(?= ?[,:;!.]) ?+[,:;!.]++ ?+(?:[-–—] )?+";

    private static final Pattern GREETING = Pattern.compile(
            "(?:hello|hi|hey|good (?:morning|afternoon|evening)|salut(?:are)?+|bun" + A + "(?: ziua| seara"
                    + "| diminea" + T + "a)?+)" + GREETING_SEPARATOR, FLAGS);

    // "Hello there" style greetings are unambiguous, so a space is enough.
    private static final Pattern LONG_GREETING = Pattern.compile(
            "(?:hello there|hi there|bun" + A + " ziua|bun" + A + " seara)" + SEPARATOR, FLAGS);

    private static final Pattern ENGLISH_PREFIX = Pattern.compile(
            "(?:"
                    + "(?:can|could|would|will) you (?:please |kindly )?+"
                    + "(?:tell me|explain(?: to me)?+|show me|let me know)"
                    // Without one of the verbs above, "can you" is only polite next to "please".
                    + "|(?:can|could|would|will) you (?:please|kindly)"
                    + "|please|pls|plz|kindly"
                    + "|tell me|let me know"
                    + "|i(?: would|['’]d) like to (?:know|ask)"
                    + "|i (?:want|need) to know"
                    + ")" + SEPARATOR, FLAGS);

    private static final String RO_TELL = "(?:spui|spune" + T + "i|explici|explica" + T + "i|ar" + A + T + "i|ar"
            + A + "ta" + T + "i|zici|zice" + T + "i)";

    private static final Pattern ROMANIAN_PREFIX = Pattern.compile(
            "(?:"
                    // te rog, vă rog frumos
                    + "(?:te|v" + A + ") rog(?: frumos)?+"
                    // poți să-mi spui, puteți să îmi explicați, ai putea să mi spui
                    + "|(?:po" + T + "i|pute" + T + "i|ai putea|a" + T + "i putea) (?:s" + A + "(?: |-))?+"
                    + "(?:" + I + "mi |mi[- ])" + RO_TELL
                    // îmi poți spune, mi-ai putea explica
                    + "|(?:" + I + "mi |mi-)(?:po" + T + "i|pute" + T + "i|ai putea|a" + T + "i putea) "
                    + "(?:spune|explica|ar" + A + "ta|zice)"
                    // spune-mi, explicați-mi
                    + "|(?:spune|spune" + T + "i|explic" + A + "|explica" + T + "i)-mi"
                    // aș dori să știu, aș vrea să aflu
                    + "|a" + S + " (?:dori|vrea) s" + A + " (?:" + S + "tiu|aflu|" + I + "ntreb)"
                    + ")" + SEPARATOR, FLAGS);

    private static final List<Pattern> PREFIXES =
            List.of(GREETING, LONG_GREETING, ENGLISH_PREFIX, ROMANIAN_PREFIX);

    // The look-behind lets a match start only at the first character of a run.
    private static final Pattern TRAILING_QUESTION_MARKS = Pattern.compile("(?<![?？؟ ])[?？؟ ]++\\z");

    private static final Pattern LETTER_OR_DIGIT = Pattern.compile("[\\p{L}\\p{N}]");

    private record Rule(String name, UnaryOperator<String> apply) {
    }

    private final List<Rule> rules;
    private final int maxLength;

    public QueryNormalizer(boolean stripPolitePrefixes, boolean trimQuestionMark, int maxLength) {
        if (maxLength <= 0) {
            throw new IllegalArgumentException("Maximum query length must be positive, got " + maxLength);
        }
        this.maxLength = maxLength;
        List<Rule> ordered = new ArrayList<>();
        ordered.add(new Rule("remove-invisible", q -> INVISIBLE.matcher(q).replaceAll("")));
        ordered.add(new Rule("unicode-nfc", q -> Normalizer.normalize(q, Normalizer.Form.NFC)));
        ordered.add(new Rule("collapse-whitespace", q -> WHITESPACE.matcher(q).replaceAll(" ").strip()));
        if (stripPolitePrefixes) {
            ordered.add(new Rule("strip-polite-prefixes", QueryNormalizer::stripPolitePrefixes));
        }
        if (trimQuestionMark) {
            ordered.add(new Rule("trim-question-marks", QueryNormalizer::trimQuestionMarks));
        }
        this.rules = List.copyOf(ordered);
    }

    /** Names of the enabled rules, in the order they run. */
    public List<String> ruleNames() {
        return rules.stream().map(Rule::name).toList();
    }

    /**
     * @throws InvalidQueryException if the query is missing, longer than the cap, or has no visible text
     */
    public NormalizedQuery normalize(String query) {
        if (query == null) {
            throw reject("The query is missing");
        }
        // Checked first: no pattern ever sees more than maxLength characters.
        if (query.length() > maxLength) {
            throw reject("The query is " + query.length() + " characters long; the limit is " + maxLength);
        }
        String result = query;
        for (Rule rule : rules) {
            result = rule.apply().apply(result);
        }
        if (result.isEmpty()) {
            throw reject("The query is empty");
        }
        log.info("Query normalized: original=\"{}\" normalized=\"{}\"", forLog(query), forLog(result));
        return new NormalizedQuery(query, result);
    }

    private static InvalidQueryException reject(String reason) {
        log.warn("Query rejected: {}", reason);
        return new InvalidQueryException(reason);
    }

    /**
     * Removes prefixes from the front until none matches. It moves a start position forward and copies the
     * string once at the end, so many stacked prefixes stay cheap.
     */
    private static String stripPolitePrefixes(String query) {
        int lastContent = lastLetterOrDigit(query);
        int start = 0;
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (Pattern prefix : PREFIXES) {
                Matcher m = prefix.matcher(query).region(start, query.length());
                // Only strip when something searchable is left afterwards.
                if (m.lookingAt() && m.end() <= lastContent) {
                    start = m.end();
                    stripped = true;
                    break;
                }
            }
        }
        return query.substring(start);
    }

    /** Index of the last letter or digit, or -1. */
    private static int lastLetterOrDigit(String s) {
        Matcher m = LETTER_OR_DIGIT.matcher(s);
        for (int i = s.length() - 1; i >= 0; i--) {
            if (m.region(i, s.length()).lookingAt()) {
                return i;
            }
        }
        return -1;
    }

    private static String trimQuestionMarks(String query) {
        String trimmed = TRAILING_QUESTION_MARKS.matcher(query).replaceFirst("");
        // A query made only of question marks is kept as it is.
        return trimmed.isEmpty() ? query : trimmed;
    }

    /** Keeps the text readable in the log while stopping it from forging new log lines or quotes. */
    public static String forLog(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c) || c == ' ' || c == ' '
                            || Character.getType(c) == Character.FORMAT) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
