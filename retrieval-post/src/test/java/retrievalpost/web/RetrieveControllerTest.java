package retrievalpost.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import retrievalpost.rerank.RerankService;
import retrievalpost.rerank.Reranker;
import retrievalpost.retrieval.CandidateSource;
import retrievalpost.retrieval.Candidates;
import retrievalpost.retrieval.SearchRejectedException;
import retrievalpost.retrieval.SearchUnavailableException;
import retrievalpost.stitch.StitchService;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code /retrieve} with a stubbed search and reranker: nothing else needs to run. */
class RetrieveControllerTest {

    /** Reverses the order: the last candidate scores highest. */
    private static final Reranker REVERSE = (query, texts) -> IntStream.range(0, texts.size())
            .mapToObj(i -> new Reranker.Score(i, i))
            .toList();

    private static final CandidateSource FOUR = (params, limit) -> new Candidates("q", "q", "_shared", null, "latest",
            IntStream.range(0, 4)
                    .mapToObj(i -> new Candidates.Hit("id" + i, 1.0 - i * 0.1, "text" + i, Map.of()))
                    .toList());

    private RerankService service;

    @AfterEach
    void close() {
        if (service != null) {
            service.close();
        }
    }

    private MockMvc mvc(CandidateSource source, Reranker reranker) {
        service = new RerankService(reranker, 2, Duration.ofSeconds(1));
        var settings = new RetrieveController.RetrieveSettings(20, true, "model@rev");
        return MockMvcBuilders.standaloneSetup(new RetrieveController(source, service,
                new StitchService((document, indexes) -> Map.of(), String::length, 1000, 1), settings)).build();
    }

    @Test
    void asksForTopNAndReturnsTheRerankedTopK() throws Exception {
        int[] asked = new int[1];
        CandidateSource source = (params, limit) -> {
            asked[0] = limit;
            assertThat(params).containsOnlyKeys("q");
            return FOUR.search(params, limit);
        };

        mvc(source, REVERSE).perform(get("/retrieve").param("q", "q").param("rerank", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reranked").value(true))
                .andExpect(jsonPath("$.model").value("model@rev"))
                .andExpect(jsonPath("$.candidates").value(4))
                .andExpect(jsonPath("$.results", hasSize(2)))
                .andExpect(jsonPath("$.results[0].id").value("id3"))
                .andExpect(jsonPath("$.results[0].originalRank").value(4))
                .andExpect(jsonPath("$.results[1].id").value("id2"))
                .andExpect(jsonPath("$.context.blocks[0].text").value("text3"));

        assertThat(asked[0]).isEqualTo(20);
    }

    @Test
    void stillSucceedsInTheOriginalOrderWhenTheRerankerFails() throws Exception {
        Reranker broken = (query, texts) -> {
            throw new IllegalStateException("boom");
        };

        mvc(FOUR, broken).perform(get("/retrieve").param("q", "q"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reranked").value(false))
                .andExpect(jsonPath("$.fallbackReason").value("reranker unavailable"))
                .andExpect(jsonPath("$.results", hasSize(2)))
                .andExpect(jsonPath("$.results[0].id").value("id0"));
    }

    @Test
    void rerankFalseGivesTheBaseline() throws Exception {
        mvc(FOUR, REVERSE).perform(get("/retrieve").param("q", "q").param("rerank", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reranked").value(false))
                .andExpect(jsonPath("$.results[0].id").value("id0"));
    }

    @Test
    void passesTheVersionOnToTheSearch() throws Exception {
        CandidateSource source = (params, limit) -> {
            assertThat(params).containsOnlyKeys("q", "version");
            assertThat(params.get("version")).containsExactly("1");
            Candidates all = FOUR.search(params, limit);
            return new Candidates(all.original(), all.normalized(), all.tenant(), null, "version 1", all.results());
        };

        mvc(source, REVERSE).perform(get("/retrieve").param("q", "q").param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versions").value("version 1"));
    }

    @Test
    void rejectsUnknownParametersAndValues() throws Exception {
        MockMvc mvc = mvc(FOUR, REVERSE);

        mvc.perform(get("/retrieve").param("q", "q").param("limit", "5")).andExpect(status().isBadRequest());
        mvc.perform(get("/retrieve").param("q", "q").param("rerank", "yes")).andExpect(status().isBadRequest());
    }

    @Test
    void passesOnARejectedSearch() throws Exception {
        CandidateSource rejecting = (params, limit) -> {
            throw new SearchRejectedException(400, "{\"detail\":\"Unknown field\"}");
        };

        mvc(rejecting, REVERSE).perform(get("/retrieve").param("q", "q"))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("{\"detail\":\"Unknown field\"}"));
    }

    @Test
    void answers503WhenTheSearchIsDown() throws Exception {
        CandidateSource down = (params, limit) -> {
            throw new SearchUnavailableException(new IllegalStateException("down"));
        };

        mvc(down, REVERSE).perform(get("/retrieve").param("q", "q")).andExpect(status().isServiceUnavailable());
    }
}
