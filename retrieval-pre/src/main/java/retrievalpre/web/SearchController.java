package retrievalpre.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import retrievalpre.filter.InvalidFilterException;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.InvalidQueryException;
import retrievalpre.query.QueryNormalizer;
import retrievalpre.search.SearchResponse;
import retrievalpre.search.SearchService;
import retrievalpre.search.SearchUnavailableException;

import java.util.List;
import java.util.Set;

/**
 * {@code GET /search?q=...&tenant=...&filter=field:operator:value&version=N} (S3-T1, S2-T2). Through the gateway:
 * {@code /retrieval-pre/search}. Without {@code version} only the latest version of each document is searched.
 */
@RestController
public class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class);
    private static final Set<String> PARAMETERS = Set.of("q", "tenant", "filter", "limit", "version");

    private final SearchService search;
    private final MetadataFilterParser parser;

    public SearchController(SearchService search, MetadataFilterParser parser) {
        this.search = search;
        this.parser = parser;
    }

    // The whole parameter map: binding to List<String> would split a single filter at its commas.
    @GetMapping("/search")
    public SearchResponse search(@RequestParam MultiValueMap<String, String> params) {
        // A misspelled parameter must not silently turn into an unfiltered search.
        for (String name : params.keySet()) {
            if (!PARAMETERS.contains(name)) {
                String shown = name.length() <= 40 ? name : name.substring(0, 40) + "...";
                throw new InvalidFilterException("Unknown parameter '" + shown
                        + "'. Use q, tenant, filter, limit and version");
            }
        }
        return search.search(single(params, "q"), single(params, "tenant"), params.get("filter"),
                single(params, "limit"), single(params, "version"));
    }

    private static String single(MultiValueMap<String, String> params, String name) {
        List<String> values = params.get(name);
        if (values == null) {
            return null;
        }
        if (values.size() > 1) {
            throw new InvalidFilterException("Parameter '" + name + "' may be given only once");
        }
        return values.getFirst();
    }

    @ExceptionHandler(InvalidFilterException.class)
    ProblemDetail invalidFilter(InvalidFilterException e) {
        log.warn("Search rejected: {}", QueryNormalizer.forLog(e.getMessage()));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                e.getMessage() + ". Valid fields: " + String.join(", ", parser.fieldNames()));
        problem.setTitle("Invalid search request");
        problem.setProperty("validFields", parser.validFields());
        problem.setProperty("syntax", MetadataFilterParser.SYNTAX);
        return problem;
    }

    @ExceptionHandler(InvalidQueryException.class)
    ProblemDetail invalidQuery(InvalidQueryException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(SearchUnavailableException.class)
    ProblemDetail unavailable(SearchUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
}
