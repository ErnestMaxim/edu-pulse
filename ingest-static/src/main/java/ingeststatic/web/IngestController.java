package ingeststatic.web;

import ingeststatic.ingest.IngestResult;
import ingeststatic.ingest.IngestionService;
import ingeststatic.ingest.IngestionService.IngestionInProgressException;
import ingeststatic.source.InvalidDocumentException;
import ingeststatic.store.ChunkStore.ManifestEntry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * {@code POST /ingest} scans the whole resource folder; {@code POST /ingest/file?path=...} ingests one file;
 * {@code GET /ingest/manifest} lists what is stored. Through the gateway: {@code /ingest-static/ingest}.
 */
@RestController
@RequestMapping("/ingest")
public class IngestController {

    private final IngestionService service;

    public IngestController(IngestionService service) {
        this.service = service;
    }

    @PostMapping
    public IngestResult.Report ingestAll() {
        return service.ingestAll();
    }

    @PostMapping("/file")
    public ResponseEntity<IngestResult> ingestFile(@RequestParam String path) {
        IngestResult result = service.ingestRelative(path);
        HttpStatus status = result.status() == IngestResult.Status.FAILED ? HttpStatus.UNPROCESSABLE_CONTENT
                : HttpStatus.OK;
        return ResponseEntity.status(status).body(result);
    }

    @GetMapping("/manifest")
    public List<ManifestEntry> manifest() {
        return service.manifest();
    }

    @ExceptionHandler(InvalidDocumentException.class)
    ProblemDetail invalid(InvalidDocumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IngestionInProgressException.class)
    ProblemDetail busy(IngestionInProgressException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
