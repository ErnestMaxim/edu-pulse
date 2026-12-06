package retrievalpre.filter;

import java.util.List;
import java.util.stream.Collectors;

/**
 * One validated comparison.
 *
 * @param values typed values ({@code String}, {@code Integer} or {@code Boolean}); more than one only for
 *               {@link FilterOperator#IN}
 */
public record FilterCondition(FilterField field, FilterOperator operator, List<Object> values) {

    public FilterCondition {
        values = List.copyOf(values);
        if (values.isEmpty() || (operator != FilterOperator.IN && values.size() != 1)) {
            throw new IllegalArgumentException("Wrong number of values for " + operator + ": " + values.size());
        }
    }

    /** Readable form for logs and responses. It is never sent to the database. */
    public String describe() {
        String shown = values.stream()
                .map(v -> v instanceof String s ? "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'" : v.toString())
                .collect(Collectors.joining(", "));
        return field.key() + " " + operator.token() + " "
                + (operator == FilterOperator.IN ? "[" + shown + "]" : shown);
    }
}
