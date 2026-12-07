package retrievalpre.filter;

import org.springframework.ai.vectorstore.filter.Filter;

import java.util.List;
import java.util.Optional;

/**
 * Builds the vector store filter from validated objects only. Spring AI's converter then writes each value as
 * an escaped literal, so no part of the caller's filter string is used as query text.
 */
public final class FilterExpressions {

    public static final String TENANT_KEY = "tenant_id";
    public static final String SHARED_TENANT = "_shared";

    private FilterExpressions() {
    }

    /**
     * Which versions of each document a search sees (S2-T2).
     *
     * @param version the explicit {@code version} parameter, or null
     * @return {@code version == N} when a version is asked for; nothing when the caller's own filter already
     *         names {@code version} or {@code is_latest}; otherwise {@code is_latest == true}, the default
     */
    public static Optional<Filter.Expression> versionScope(Optional<MetadataFilter> filter, Integer version) {
        if (version != null) {
            return Optional.of(new Filter.Expression(Filter.ExpressionType.EQ,
                    new Filter.Key(FilterField.VERSION.key()), new Filter.Value(version)));
        }
        if (filter.isPresent() && filter.get().mentionsAny(FilterField.VERSION, FilterField.IS_LATEST)) {
            return Optional.empty();
        }
        return Optional.of(new Filter.Expression(Filter.ExpressionType.EQ,
                new Filter.Key(FilterField.IS_LATEST.key()), new Filter.Value(true)));
    }

    /** Readable form of {@link #versionScope} for responses and logs. */
    public static String describeVersions(Optional<MetadataFilter> filter, Integer version) {
        if (version != null) {
            return "version " + version;
        }
        return versionScope(filter, version).isPresent() ? "latest" : "as filtered";
    }

    /** The latest version of the tenant's own and the shared documents, narrowed by the caller's filter. */
    public static Filter.Expression scoped(String tenantId, Optional<MetadataFilter> filter) {
        return scoped(tenantId, filter, null);
    }

    /**
     * The tenant's own and the shared documents, limited to the versions of {@link #versionScope} and narrowed by
     * the caller's filter if there is one.
     */
    public static Filter.Expression scoped(String tenantId, Optional<MetadataFilter> filter, Integer version) {
        List<Object> tenants = SHARED_TENANT.equals(tenantId)
                ? List.of(SHARED_TENANT)
                : List.of(tenantId, SHARED_TENANT);
        Filter.Expression result = new Filter.Expression(Filter.ExpressionType.IN,
                new Filter.Key(TENANT_KEY), new Filter.Value(tenants));
        Optional<Filter.Expression> versions = versionScope(filter, version);
        if (versions.isPresent()) {
            result = new Filter.Expression(Filter.ExpressionType.AND, result, versions.get());
        }
        if (filter.isPresent()) {
            for (List<FilterCondition> clause : filter.get().clauses()) {
                result = new Filter.Expression(Filter.ExpressionType.AND, result, anyOf(clause));
            }
        }
        return result;
    }

    private static Filter.Operand anyOf(List<FilterCondition> clause) {
        Filter.Expression result = comparison(clause.getFirst());
        if (clause.size() == 1) {
            return result;
        }
        for (FilterCondition next : clause.subList(1, clause.size())) {
            result = new Filter.Expression(Filter.ExpressionType.OR, result, comparison(next));
        }
        // The group puts parentheses around the alternatives; without them AND would bind first.
        return new Filter.Group(result);
    }

    private static Filter.Expression comparison(FilterCondition c) {
        Filter.ExpressionType type = switch (c.operator()) {
            case EQ -> Filter.ExpressionType.EQ;
            case NE -> Filter.ExpressionType.NE;
            case IN -> Filter.ExpressionType.IN;
            case GT -> Filter.ExpressionType.GT;
            case GTE -> Filter.ExpressionType.GTE;
            case LT -> Filter.ExpressionType.LT;
            case LTE -> Filter.ExpressionType.LTE;
        };
        Object value = c.operator() == FilterOperator.IN ? c.values() : c.values().getFirst();
        return new Filter.Expression(type, new Filter.Key(c.field().key()), new Filter.Value(value));
    }
}
