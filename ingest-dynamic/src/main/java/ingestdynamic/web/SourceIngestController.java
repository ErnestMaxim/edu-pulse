package ingestdynamic.web;

import ingestcore.ingest.IngestResult;
import ingestdynamic.config.DynamicIngestProperties;
import ingestdynamic.ingest.RemoteIngestionService;
import ingestdynamic.ingest.RemoteIngestionService.IngestionInProgressException;
import ingestdynamic.source.SourceRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * {@code POST /ingest/sources} ingests a batch of web pages, PDFs and GitHub docs folders. Through the gateway:
 * {@code /ingest-dynamic/ingest/sources}.
 *
 * <p>The answer is 200 with one result per document even when some sources failed: the failures are in the
 * report, with their reason. 400 means the request itself is unusable (no sources, too many).
 */
@RestController
@RequestMapping("/ingest")
public class SourceIngestController {

    /** Request body. */
    public record BatchRequest(List<SourceRequest> sources) {
    }

    private final RemoteIngestionService service;
    private final int maxBatchSize;

    public SourceIngestController(RemoteIngestionService service, DynamicIngestProperties props) {
        this.service = service;
        this.maxBatchSize = props.ingest().maxBatchSize();
    }

    @PostMapping("/sources")
    public IngestResult.Report ingest(@RequestBody BatchRequest request) {
        List<SourceRequest> sources = request == null || request.sources() == null ? List.of() : request.sources();
        if (sources.isEmpty()) {
            throw new BadBatchException("The request has no sources");
        }
        if (sources.size() > maxBatchSize) {
            throw new BadBatchException("At most " + maxBatchSize + " sources per request (app.ingest.max-batch-size),"
                    + " got " + sources.size());
        }
        return service.ingestBatch(sources);
    }

    @ExceptionHandler(BadBatchException.class)
    ProblemDetail badBatch(BadBatchException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IngestionInProgressException.class)
    ProblemDetail busy(IngestionInProgressException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    static class BadBatchException extends RuntimeException {
        BadBatchException(String message) {
            super(message);
        }
    }
}
