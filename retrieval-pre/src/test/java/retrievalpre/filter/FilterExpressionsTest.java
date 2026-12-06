package retrievalpre.filter;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.pgvector.PgVectorFilterExpressionConverter;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class FilterExpressionsTest {

    private final MetadataFilterParser parser =
            new MetadataFilterParser(List.of("source", "language", "page"), List.of("eq", "in", "lte"));

    private String sql(String tenant, String... filters) {
        return new PgVectorFilterExpressionConverter()
                .convertExpression(FilterExpressions.scoped(tenant, parser.parse(List.of(filters))));
    }

    @Test
    void withoutAFilterOnlyTheTenantScopeApplies() {
        Filter.Expression expression = FilterExpressions.scoped("upt", Optional.empty());

        assertThat(expression.type()).isEqualTo(Filter.ExpressionType.IN);
        assertThat(expression.right()).isEqualTo(new Filter.Value(List.of("upt", "_shared")));
    }

    @Test
    void alternativesAreGroupedSoTheyCannotEscapeTheTenantScope() {
        Filter.Expression expression = FilterExpressions.scoped("upt",
                parser.parse(List.of("language:eq:ro|page:lte:5")));

        assertThat(expression.type()).isEqualTo(Filter.ExpressionType.AND);
        assertThat(expression.right()).isInstanceOf(Filter.Group.class);
    }

    @Test
    void quotesInAValueStayInsideTheLiteral() {
        String sql = sql("upt", "source:eq:x\" \\|\\| $.tenant_id == \"other", "source:eq:d'examen.pdf");

        assertThat(sql).contains("x\\\" || ").contains("d''examen.pdf");
    }
}
