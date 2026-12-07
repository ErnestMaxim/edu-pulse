package retrievalpost.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import retrievalpost.rerank.RerankService;
import retrievalpost.retrieval.CandidateSource;
import retrievalpost.retrieval.Candidates;
import retrievalpost.retrieval.SearchRejectedException;
import retrievalpost.retrieval.SearchUnavailableException;
import retrievalpost.stitch.StitchService;

import java.util.List;
import java.util.Set;

/**
 * {@code GET /retrieve?q=...&tenant=...&filter=...&version=N&rerank=true} (S4-T1): search for top-N, rerank,
 * return top-k. Through the gateway: {@code /retrieval-post/retrieve}. {@code version} is passed to retrieval-pre
 * unchanged; without it only the latest version of each document is searched (S2-T2).
 */
@RestController
public class RetrieveController {

    private static final Logger log = LoggerFactory.getLogger(RetrieveController.class);

    private static final Set<String> PARAMETERS = Set.of("q", "tenant", "filter", "version", "rerank");

    private final CandidateSource source;
    private final RerankService rerankService;
    private final StitchService stitchService;
    private final int topN;
    private final boolean enabled;
    private final String model;

    public RetrieveController(CandidateSource source, RerankService rerankService, StitchService stitchService,
                              RetrieveSettings settings) {
        this.source = source;
        this.rerankService = rerankService;
        this.stitchService = stitchService;
        this.topN = settings.topN();
        this.enabled = settings.enabled();
        this.model = settings.model();
    }

    /** What the controller needs from the configuration. */
    public record RetrieveSettings(int topN, boolean enabled, String model) {
    }

    @GetMapping("/retrieve")
    public ResponseEntity<Object> retrieve(@RequestParam MultiValueMap<String, String> params) {
        MultiValueMap<String, String> forward = new LinkedMultiValueMap<>();
        for (var entry : params.entrySet()) {
            if (!PARAMETERS.contains(entry.getKey())) {
                return badRequest("Unknown parameter. Use q, tenant, filter, version and rerank");
            }
            if (!entry.getKey().equals("rerank")) {
                forward.put(entry.getKey(), entry.getValue());
            }
        }
        List<String> rerank = params.getOrDefault("rerank", List.of("true"));
        if (rerank.size() != 1 || !(rerank.getFirst().equals("true") || rerank.getFirst().equals("false"))) {
            return badRequest("Parameter 'rerank' accepts true or false, once");
        }

        Candidates found = source.search(forward, topN);
        boolean asked = enabled && rerank.getFirst().equals("true");
        var outcome = rerankService.rerank(found.normalized(), found.results(), Candidates.Hit::text, asked);
        List<RetrieveResponse.Result> results = outcome.results().stream()
                .map(r -> new RetrieveResponse.Result(r.item().id(), r.item().text(), r.item().metadata(),
                        r.item().score(), r.score(), r.originalIndex() + 1))
                .toList();
        return ResponseEntity.ok(new RetrieveResponse(found.original(), found.normalized(), found.tenant(),
                found.filter(), found.versions(), outcome.reranked(), model, outcome.fallbackReason(), found.results().size(),
                outcome.millis(), results,
                stitchService.stitch(outcome.results().stream().map(RerankService.Ranked::item).toList())));
    }

    private static ResponseEntity<Object> badRequest(String detail) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail));
    }

    @ExceptionHandler(SearchRejectedException.class)
    ResponseEntity<String> rejected(SearchRejectedException e) {
        return ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(e.body());
    }

    @ExceptionHandler(SearchUnavailableException.class)
    ProblemDetail unavailable(SearchUnavailableException e) {
        log.error("retrieval-pre failed", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
}
