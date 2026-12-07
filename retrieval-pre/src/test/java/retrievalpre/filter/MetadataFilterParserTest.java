package retrievalpre.filter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MetadataFilterParserTest {

    private static final List<String> FIELDS =
            List.of("doc_id", "source", "doc_category", "language", "version", "page", "is_latest");
    private static final List<String> OPERATORS = List.of("eq", "ne", "in", "gt", "gte", "lt", "lte");

    private final MetadataFilterParser parser = new MetadataFilterParser(FIELDS, OPERATORS);

    private MetadataFilter parse(String... parameters) {
        return parser.parse(Arrays.asList(parameters)).orElseThrow();
    }

    @Test
    void parametersAreAndedAndPipesAreOred() {
        MetadataFilter filter = parse("doc_category:eq:internal_policy", "language:eq:ro|language:eq:en",
                "page:lte:5");

        assertThat(filter.describe()).isEqualTo("doc_category eq 'INTERNAL_POLICY' AND "
                + "(language eq 'ro' OR language eq 'en') AND page lte 5");
    }

    @Test
    void valuesAreTyped() {
        MetadataFilter filter = parse("page:in:1,2", "is_latest:eq:true", "version:gt:1");

        assertThat(filter.clauses()).extracting(c -> c.getFirst().values())
                .containsExactly(List.of(1, 2), List.of(true), List.of(1));
    }

    @Test
    void docIdIsNormalizedAndEscapesAreRemoved() {
        MetadataFilter filter = parse("doc_id:eq:UPT/Internal_Policy/Reg.pdf",
                "source:in:a\\,b.pdf,c\\|d.pdf,e\\\\f.pdf");

        assertThat(filter.clauses().get(0).getFirst().values())
                .containsExactly("upt/internal_policy/reg.pdf");
        assertThat(filter.clauses().get(1).getFirst().values())
                .containsExactly("a,b.pdf", "c|d.pdf", "e\\f.pdf");
    }

    @Test
    void onlyInSplitsAtCommasAndColonsStayInTheValue() {
        assertThat(parse("source:eq:a,b: final.pdf").clauses().getFirst().getFirst().values())
                .containsExactly("a,b: final.pdf");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void noFilterGivesAnEmptyResult(String parameter) {
        assertThat(parser.parse(Collections.singletonList(parameter))).isEmpty();
        assertThat(parser.parse(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "tenant_id:eq:other",             // server-controlled, not filterable
            "checksum:eq:abc",                // not whitelisted
            "Page:eq:1",                      // names are exact
            "page:like:1",                    // unknown operator
            "language:gt:en",                 // operator does not fit the type
            "page:eq:abc",
            "page:eq:0",
            "page:eq:1.5",
            "page:eq:9999999999",
            "is_latest:eq:yes",
            "language:eq:fr",
            "doc_category:eq:OTHER",
            "page:eq:",
            "page:in:1,,2",
            "page",
            "page:1",
            "page:eq:1|",
            "page:eq:1||page:eq:2",
            "source:eq:a\\b",                 // stray backslash
            "source:eq:a\\",
            "source:eq:line\nbreak",
            "'; DROP TABLE vector_store; --"
    })
    void rejectsInvalidFilters(String parameter) {
        assertThatThrownBy(() -> parser.parse(List.of(parameter))).isInstanceOf(InvalidFilterException.class);
    }

    @Test
    void oneBadConditionRejectsTheWholeFilter() {
        assertThatThrownBy(() -> parse("page:eq:1", "language:eq:ro|secret:eq:1"))
                .isInstanceOf(InvalidFilterException.class)
                .hasMessageContaining("secret");
    }

    @Test
    void enforcesTheSizeLimits() {
        assertThatThrownBy(() -> parse(String.join("|", Collections.nCopies(21, "page:eq:1"))))
                .hasMessageContaining("Too many conditions");
        assertThatThrownBy(() -> parse("page:in:" + String.join(",", Collections.nCopies(51, "1"))))
                .hasMessageContaining("Too many values");
        assertThatThrownBy(() -> parse("source:eq:" + "a".repeat(513))).hasMessageContaining("longer");
        assertThatThrownBy(() -> parse("source:eq:" + "a".repeat(4000))).hasMessageContaining("longer");
    }

    @Test
    void theConfigurationNarrowsTheWhitelist() {
        MetadataFilterParser narrow = new MetadataFilterParser(List.of("page"), List.of("eq"));

        assertThatThrownBy(() -> narrow.parse(List.of("language:eq:ro"))).isInstanceOf(InvalidFilterException.class);
        assertThatThrownBy(() -> narrow.parse(List.of("page:gt:1"))).isInstanceOf(InvalidFilterException.class);
        assertThat(narrow.validFields()).containsOnlyKeys("page");
    }

    @Test
    void unknownNamesInTheConfigurationStopTheStartup() {
        assertThatThrownBy(() -> new MetadataFilterParser(List.of("pagee"), OPERATORS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MetadataFilterParser(FIELDS, List.of("like")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
