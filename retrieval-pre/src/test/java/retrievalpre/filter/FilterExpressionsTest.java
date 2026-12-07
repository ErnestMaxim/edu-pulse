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
    void withoutAFilterTheTenantScopeAndTheLatestVersionApply() {
        Filter.Expression expression = FilterExpressions.scoped("upt", Optional.empty());

        assertThat(expression.type()).isEqualTo(Filter.ExpressionType.AND);
        Filter.Expression tenant = (Filter.Expression) expression.left();
        assertThat(tenant.type()).isEqualTo(Filter.ExpressionType.IN);
        assertThat(tenant.right()).isEqualTo(new Filter.Value(List.of("upt", "_shared")));
        assertThat(expression.right()).isEqualTo(new Filter.Expression(Filter.ExpressionType.EQ,
                new Filter.Key("is_latest"), new Filter.Value(true)));
        assertThat(sql("upt")).isEqualTo("metadata::jsonb @@ '($.\"tenant_id\" == \"upt\" || $.\"tenant_id\" == "
                + "\"_shared\") && $.\"is_latest\" == true'::jsonpath");
    }

    @Test
    void anExplicitVersionReplacesTheLatestDefault() {
        String sql = new PgVectorFilterExpressionConverter()
                .convertExpression(FilterExpressions.scoped("upt", Optional.empty(), 1));

        assertThat(sql).contains("$.\"version\" == 1").doesNotContain("is_latest");
        assertThat(FilterExpressions.describeVersions(Optional.empty(), 1)).isEqualTo("version 1");
    }

    @Test
    void aFilterOnVersionOrIsLatestTurnsTheDefaultOff() {
        MetadataFilterParser all = new MetadataFilterParser(List.of("language", "version", "is_latest"),
                List.of("eq", "gte"));
        for (String filter : List.of("version:gte:2", "is_latest:eq:false", "language:eq:ro|version:eq:1")) {
            Optional<MetadataFilter> parsed = all.parse(List.of(filter));

            assertThat(FilterExpressions.versionScope(parsed, null)).as(filter).isEmpty();
            assertThat(FilterExpressions.describeVersions(parsed, null)).isEqualTo("as filtered");
        }
        Optional<MetadataFilter> other = all.parse(List.of("language:eq:ro"));
        assertThat(FilterExpressions.describeVersions(other, null)).isEqualTo("latest");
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
