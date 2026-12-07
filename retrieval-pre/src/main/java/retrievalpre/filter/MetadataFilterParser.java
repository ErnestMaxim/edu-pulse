package retrievalpre.filter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns {@code filter} URL parameters into a {@link MetadataFilter} (S3-T1).
 *
 * <pre>
 * filter=field:operator:value              one condition
 * filter=a:eq:1|b:eq:2                     OR inside one parameter
 * filter=a:eq:1&amp;filter=b:eq:2             AND between parameters
 * filter=a:in:x,y                          several values
 * </pre>
 *
 * A literal {@code |}, {@code ,} or {@code \} inside a value is written with a backslash in front.
 * Everything is checked against the whitelist; the first problem rejects the whole request.
 */
public final class MetadataFilterParser {

    public static final String SYNTAX = "filter=field:operator:value; join alternatives with | (OR); "
            + "repeat the filter parameter to combine with AND; separate the values of 'in' with commas";

    static final int MAX_PARAMETER_LENGTH = 4000;
    static final int MAX_CONDITIONS = 20;
    static final int MAX_IN_VALUES = 50;
    static final int MAX_VALUE_LENGTH = 512;

    private final Map<String, FilterField> fields = new LinkedHashMap<>();
    private final Set<FilterOperator> operators = EnumSet.noneOf(FilterOperator.class);

    /**
     * @throws IllegalArgumentException if the configuration names an unknown field or operator
     */
    public MetadataFilterParser(Collection<String> allowedFields, Collection<String> allowedOperators) {
        for (String name : allowedFields) {
            String key = name.strip();
            fields.put(key, FilterField.fromKey(key).orElseThrow(
                    () -> new IllegalArgumentException("Unknown field in allowed-fields: " + key)));
        }
        for (String name : allowedOperators) {
            String token = name.strip();
            operators.add(FilterOperator.fromToken(token).orElseThrow(
                    () -> new IllegalArgumentException("Unknown operator in allowed-operators: " + token)));
        }
        if (fields.isEmpty() || operators.isEmpty()) {
            throw new IllegalArgumentException("At least one filter field and one operator must be allowed");
        }
    }

    /**
     * @param parameters the values of every {@code filter} parameter; may be null
     * @return empty when there is no filter (absent or blank), so the standard search runs
     * @throws InvalidFilterException if any part is not accepted
     */
    public Optional<MetadataFilter> parse(List<String> parameters) {
        if (parameters == null) {
            return Optional.empty();
        }
        List<List<FilterCondition>> clauses = new ArrayList<>();
        int total = 0;
        for (String parameter : parameters) {
            if (parameter == null || parameter.isBlank()) {
                continue;
            }
            if (parameter.length() > MAX_PARAMETER_LENGTH) {
                throw new InvalidFilterException("A filter parameter is longer than " + MAX_PARAMETER_LENGTH
                        + " characters");
            }
            List<FilterCondition> anyOf = new ArrayList<>();
            for (String part : split(parameter, '|')) {
                if (++total > MAX_CONDITIONS) {
                    throw new InvalidFilterException("Too many conditions; the limit is " + MAX_CONDITIONS);
                }
                anyOf.add(condition(part));
            }
            clauses.add(anyOf);
        }
        return clauses.isEmpty() ? Optional.empty() : Optional.of(new MetadataFilter(clauses));
    }

    /** The whitelist as returned with a 400: each field with its type, operators and fixed values. */
    public Map<String, Object> validFields() {
        Map<String, Object> out = new LinkedHashMap<>();
        fields.forEach((key, field) -> {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("type", field.type().name().toLowerCase(java.util.Locale.ROOT));
            info.put("operators", operatorsOf(field));
            if (!field.choices().isEmpty()) {
                info.put("values", field.choices());
            }
            out.put(key, info);
        });
        return out;
    }

    public List<String> fieldNames() {
        return List.copyOf(fields.keySet());
    }

    private List<String> operatorsOf(FilterField field) {
        return operators.stream().filter(field.type().operators()::contains).map(FilterOperator::token).toList();
    }

    private FilterCondition condition(String part) {
        int first = part.indexOf(':');
        int second = first < 0 ? -1 : part.indexOf(':', first + 1);
        if (second < 0) {
            throw new InvalidFilterException("Each condition must look like field:operator:value");
        }
        String fieldName = part.substring(0, first);
        FilterField field = fields.get(fieldName);
        if (field == null) {
            throw new InvalidFilterException("Field '" + shorten(fieldName) + "' cannot be filtered on");
        }
        String token = part.substring(first + 1, second);
        FilterOperator operator = FilterOperator.fromToken(token)
                .filter(operators::contains)
                .filter(field.type().operators()::contains)
                .orElseThrow(() -> new InvalidFilterException("Operator '" + shorten(token)
                        + "' is not allowed for field '" + field.key() + "'. Allowed: "
                        + String.join(", ", operatorsOf(field))));

        String text = part.substring(second + 1);
        List<String> raw = operator == FilterOperator.IN ? split(text, ',') : List.of(text);
        if (raw.size() > MAX_IN_VALUES) {
            throw new InvalidFilterException("Too many values for 'in'; the limit is " + MAX_IN_VALUES);
        }
        List<Object> values = new ArrayList<>(raw.size());
        for (String item : raw) {
            values.add(field.parse(checked(field, unescape(item))));
        }
        return new FilterCondition(field, operator, values);
    }

    private static String checked(FilterField field, String value) {
        if (value.isBlank()) {
            throw new InvalidFilterException("Field '" + field.key() + "' has an empty value");
        }
        if (value.length() > MAX_VALUE_LENGTH) {
            throw new InvalidFilterException("A value of '" + field.key() + "' is longer than " + MAX_VALUE_LENGTH
                    + " characters");
        }
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new InvalidFilterException("A value of '" + field.key() + "' contains control characters");
        }
        return value;
    }

    /** Splits at unescaped delimiters. Escapes stay in the pieces until {@link #unescape}. */
    private static List<String> split(String text, char delimiter) {
        List<String> pieces = new ArrayList<>();
        StringBuilder piece = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                piece.append(c).append(text.charAt(++i));
            } else if (c == delimiter) {
                pieces.add(piece.toString());
                piece.setLength(0);
            } else {
                piece.append(c);
            }
        }
        pieces.add(piece.toString());
        return pieces;
    }

    private static String unescape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
                if (next != '|' && next != ',' && next != '\\') {
                    throw new InvalidFilterException("A backslash may only come before |, a comma or a backslash");
                }
                c = next;
                i++;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String shorten(String s) {
        return s.length() <= 40 ? s : s.substring(0, 40) + "...";
    }
}
