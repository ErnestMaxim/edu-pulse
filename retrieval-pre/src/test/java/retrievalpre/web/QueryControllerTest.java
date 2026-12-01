package retrievalpre.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import retrievalpre.query.QueryNormalizer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP layer on its own: no database, model or Eureka needed. */
class QueryControllerTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new QueryController(new QueryNormalizer(true, true, 50))).build();
    }

    @Test
    void returnsTheOriginalAndNormalizedQuery() throws Exception {
        mvc.perform(get("/query/normalize").param("q", "Please, what is GDPR?"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.original").value("Please, what is GDPR?"))
                .andExpect(jsonPath("$.normalized").value("what is GDPR"));
    }

    @Test
    void answers400ForABlankQuery() throws Exception {
        mvc.perform(get("/query/normalize").param("q", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The query is empty"));
    }

    @Test
    void answers400ForATooLongQuery() throws Exception {
        mvc.perform(get("/query/normalize").param("q", "a".repeat(51)))
                .andExpect(status().isBadRequest());
    }
}
