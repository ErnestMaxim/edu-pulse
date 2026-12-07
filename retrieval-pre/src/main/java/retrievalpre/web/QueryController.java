package retrievalpre.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import retrievalpre.query.InvalidQueryException;
import retrievalpre.query.NormalizedQuery;
import retrievalpre.query.QueryNormalizer;

/**
 * {@code GET /query/normalize?q=...} shows what normalization does to a question. Through the gateway:
 * {@code /retrieval-pre/query/normalize}. The search endpoint ({@link SearchController}) uses the same normalizer.
 */
@RestController
@RequestMapping("/query")
public class QueryController {

    private final QueryNormalizer normalizer;

    public QueryController(QueryNormalizer normalizer) {
        this.normalizer = normalizer;
    }

    @GetMapping("/normalize")
    public NormalizedQuery normalize(@RequestParam("q") String query) {
        return normalizer.normalize(query);
    }

    @ExceptionHandler(InvalidQueryException.class)
    ProblemDetail invalid(InvalidQueryException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
