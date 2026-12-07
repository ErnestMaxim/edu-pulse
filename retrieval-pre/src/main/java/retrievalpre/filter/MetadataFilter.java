package retrievalpre.filter;

import java.util.List;
import java.util.stream.Collectors;

/**
 * A validated filter: all clauses must hold (AND), and a clause holds when any of its conditions does (OR).
 * Any combination of AND and OR can be written in this form.
 */
public record MetadataFilter(List<List<FilterCondition>> clauses) {

    public MetadataFilter {
        clauses = clauses.stream().map(List::copyOf).toList();
        if (clauses.isEmpty() || clauses.stream().anyMatch(List::isEmpty)) {
            throw new IllegalArgumentException("A filter needs at least one condition in every clause");
        }
    }

    /** True if any condition, in any clause, is on one of {@code fields}. */
    public boolean mentionsAny(FilterField... fields) {
        List<FilterField> wanted = List.of(fields);
        return clauses.stream().flatMap(List::stream).anyMatch(c -> wanted.contains(c.field()));
    }

    public String describe() {
        return clauses.stream()
                .map(clause -> {
                    String anyOf = clause.stream().map(FilterCondition::describe).collect(Collectors.joining(" OR "));
                    return clause.size() > 1 ? "(" + anyOf + ")" : anyOf;
                })
                .collect(Collectors.joining(" AND "));
    }
}
