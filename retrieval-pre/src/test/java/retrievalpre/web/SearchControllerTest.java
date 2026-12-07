package retrievalpre.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import retrievalpre.filter.FilterExpressions;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.QueryNormalizer;
import retrievalpre.search.SearchService;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The search endpoint with a mock vector store: no database, model or Eureka needed. */
class SearchControllerTest {

    private final VectorStore store = mock(VectorStore.class);
    private final MetadataFilterParser parser = new MetadataFilterParser(
            List.of("source", "language", "page"), List.of("eq", "in", "lte"));
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        SearchService service = new SearchService(store, new QueryNormalizer(true, true, 200), parser, 7, 0.5);
        mvc = MockMvcBuilders.standaloneSetup(new SearchController(service, parser)).build();
    }

    private SearchRequest sentRequest() {
        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(store).similaritySearch(captor.capture());
        return captor.getValue();
    }

    @Test
    void noFilterRunsTheStandardSearch() throws Exception {
        when(store.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(new Document("text", Map.of("page", 1))));

        mvc.perform(get("/search").param("q", "Please, what is GDPR?"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.normalized").value("what is GDPR"))
                .andExpect(jsonPath("$.tenant").value("_shared"))
                .andExpect(jsonPath("$.filter").value(nullValue()))
                .andExpect(jsonPath("$.results[0].text").value("text"));

        SearchRequest request = sentRequest();
        assertThat(request.getQuery()).isEqualTo("what is GDPR");
        assertThat(request.getTopK()).isEqualTo(7);
        assertThat(request.getSimilarityThreshold()).isEqualTo(0.5);
        assertThat(request.getFilterExpression())
                .isEqualTo(FilterExpressions.scoped("_shared", Optional.empty()));
    }

    @Test
    void sendsAValidatedFilterAndKeepsCommas() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("tenant", "upt").param("filter", "page:in:1,2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filter").value("page in [1, 2]"));

        assertThat(sentRequest().getFilterExpression())
                .isEqualTo(FilterExpressions.scoped("upt", parser.parse(List.of("page:in:1,2"))));
    }

    @Test
    void answers400ListingTheValidFields() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("filter", "checksum:eq:abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("Valid fields: source, language, page")))
                .andExpect(jsonPath("$.validFields.page.type").value("integer"));

        verifyNoInteractions(store);
    }

    @Test
    void rejectsAMisspelledParameterInsteadOfSearchingUnfiltered() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("filters", "page:eq:1"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(store);
    }

    @Test
    void rejectsAnInvalidTenantAndAMissingQuestion() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("tenant", "../x"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/search")).andExpect(status().isBadRequest());

        verifyNoInteractions(store);
    }

    @Test
    void limitReplacesTheConfiguredTopK() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("limit", "20")).andExpect(status().isOk());

        assertThat(sentRequest().getTopK()).isEqualTo(20);
    }

    @Test
    void rejectsALimitOutOfRange() throws Exception {
        for (String limit : List.of("0", "101", "ten", "")) {
            mvc.perform(get("/search").param("q", "exams").param("limit", limit))
                    .andExpect(status().isBadRequest());
        }

        verifyNoInteractions(store);
    }

    @Test
    void searchesTheLatestVersionByDefault() throws Exception {
        mvc.perform(get("/search").param("q", "exams"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versions").value("latest"));

        assertThat(sentRequest().getFilterExpression())
                .isEqualTo(FilterExpressions.scoped("_shared", Optional.empty(), null));
    }

    @Test
    void versionParameterSearchesThatVersionInstead() throws Exception {
        mvc.perform(get("/search").param("q", "exams").param("tenant", "upt").param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versions").value("version 1"));

        assertThat(sentRequest().getFilterExpression())
                .isEqualTo(FilterExpressions.scoped("upt", Optional.empty(), 1));
    }

    @Test
    void rejectsAnInvalidOrRepeatedVersion() throws Exception {
        for (String version : List.of("0", "-1", "one", "", "1.5", "1234567890")) {
            mvc.perform(get("/search").param("q", "exams").param("version", version))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value(containsString("'version'")));
        }
        mvc.perform(get("/search").param("q", "exams").param("version", "1").param("version", "2"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(store);
    }

    @Test
    void answers503WhenTheStoreFails() throws Exception {
        when(store.similaritySearch(any(SearchRequest.class))).thenThrow(new IllegalStateException("down"));

        mvc.perform(get("/search").param("q", "exams")).andExpect(status().isServiceUnavailable());
    }
}
