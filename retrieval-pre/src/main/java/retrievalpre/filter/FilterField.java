package retrievalpre.filter;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Every metadata field that can ever be filtered on, with its type. The names match the chunk metadata written
 * by ingestion (docs/ingestion.md). {@code app.retrieval.filter.allowed-fields} chooses which are exposed.
 *
 * <p>{@code tenant_id} is deliberately missing: tenant scoping is added by the server and a filter cannot
 * change it.
 */
public enum FilterField {
    DOC_ID("doc_id", Type.TEXT),
    SOURCE("source", Type.TEXT),
    DOC_CATEGORY("doc_category", Type.CHOICE,
            "EXTERNAL_REGULATION", "ACCREDITATION_STANDARD", "INTERNAL_POLICY", "AUDIT_REPORT"),
    LANGUAGE("language", Type.CHOICE, "ro", "en"),
    VERSION("version", Type.INTEGER),
    PAGE("page", Type.INTEGER),
    IS_LATEST("is_latest", Type.BOOLEAN);

    /** Value types, each with the operators that make sense for it. */
    public enum Type {
        TEXT(EnumSet.of(FilterOperator.EQ, FilterOperator.NE, FilterOperator.IN)),
        CHOICE(EnumSet.of(FilterOperator.EQ, FilterOperator.NE, FilterOperator.IN)),
        INTEGER(EnumSet.allOf(FilterOperator.class)),
        BOOLEAN(EnumSet.of(FilterOperator.EQ, FilterOperator.NE));

        private final Set<FilterOperator> operators;

        Type(Set<FilterOperator> operators) {
            this.operators = operators;
        }

        public Set<FilterOperator> operators() {
            return Set.copyOf(operators);
        }
    }

    // At most nine digits, so the value always fits in an int.
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,8}");

    private final String key;
    private final Type type;
    private final List<String> choices;

    FilterField(String key, Type type, String... choices) {
        this.key = key;
        this.type = type;
        this.choices = List.of(choices);
    }

    /** The metadata key, which is also the name used in URLs. */
    public String key() {
        return key;
    }

    public Type type() {
        return type;
    }

    /** Accepted values of a {@link Type#CHOICE} field; empty for the other types. */
    public List<String> choices() {
        return choices;
    }

    public static Optional<FilterField> fromKey(String key) {
        return Arrays.stream(values()).filter(f -> f.key.equals(key)).findFirst();
    }

    /**
     * Converts the text from the URL into a typed value.
     *
     * @throws InvalidFilterException if the text is not a value of this field
     */
    Object parse(String text) {
        return switch (type) {
            // doc_id is stored in NFC and lower case (see SourcePath in ingest-static).
            case TEXT -> this == DOC_ID
                    ? Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                    : text;
            case CHOICE -> choices.stream().filter(c -> c.equalsIgnoreCase(text)).findFirst()
                    .orElseThrow(() -> new InvalidFilterException(
                            "Field '" + key + "' accepts one of: " + String.join(", ", choices)));
            case INTEGER -> {
                if (!POSITIVE_INTEGER.matcher(text).matches()) {
                    throw new InvalidFilterException("Field '" + key + "' needs a whole number from 1 up");
                }
                yield Integer.valueOf(text);
            }
            case BOOLEAN -> {
                if (!text.equals("true") && !text.equals("false")) {
                    throw new InvalidFilterException("Field '" + key + "' accepts true or false");
                }
                yield Boolean.valueOf(text);
            }
        };
    }
}
