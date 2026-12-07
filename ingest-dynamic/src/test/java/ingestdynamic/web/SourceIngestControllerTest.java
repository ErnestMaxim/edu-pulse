package ingestdynamic.web;

import ingestcore.ingest.IngestResult;
import ingestcore.ingest.IngestResult.Status;
import ingestdynamic.config.DynamicIngestProperties;
import ingestdynamic.ingest.RemoteIngestionService;
import ingestdynamic.ingest.RemoteIngestionService.IngestionInProgressException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SourceIngestControllerTest {

    private final RemoteIngestionService service = mock(RemoteIngestionService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var props = new DynamicIngestProperties(
                new DynamicIngestProperties.Ingest(10, true, 5, 20, 2, "test"),
                new DynamicIngestProperties.Chunk(800, 100, 50),
                new DynamicIngestProperties.Github("https://api.github.com", "https://raw.githubusercontent.com",
                        "github.com", "", 200));
        mvc = MockMvcBuilders.standaloneSetup(new SourceIngestController(service, props)).build();
    }

    @Test
    void batchReportsEachSourceEvenWhenOneFailed() throws Exception {
        when(service.ingestBatch(any())).thenReturn(IngestResult.Report.of(List.of(
                new IngestResult("https://a.example/x", Status.INGESTED, "https://a.example/x", 3, 0, null),
                new IngestResult("https://a.example/y", Status.FAILED, null, 0, 0, "HTTP 404"))));

        mvc.perform(post("/ingest/sources").contentType(MediaType.APPLICATION_JSON).content("""
                        {"sources": [{"url": "https://a.example/x"}, {"url": "https://a.example/y"}]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ingested").value(1))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.files[1].message").value("HTTP 404"));
    }

    @Test
    void emptyOrOversizedBatchIsRejected() throws Exception {
        mvc.perform(post("/ingest/sources").contentType(MediaType.APPLICATION_JSON).content("{\"sources\": []}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/ingest/sources").contentType(MediaType.APPLICATION_JSON).content("""
                        {"sources": [{"url": "https://a/1"}, {"url": "https://a/2"}, {"url": "https://a/3"}]}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(
                        "At most 2 sources per request (app.ingest.max-batch-size), got 3"));
        verifyNoInteractions(service);
    }

    @Test
    void secondBatchWhileOneIsRunningIsAConflict() throws Exception {
        when(service.ingestBatch(any())).thenThrow(new IngestionInProgressException());

        mvc.perform(post("/ingest/sources").contentType(MediaType.APPLICATION_JSON).content("""
                        {"sources": [{"url": "https://a.example/x"}]}"""))
                .andExpect(status().isConflict());
    }
}
