package retrievalpre.search;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import retrievalpre.filter.FilterExpressions;
import retrievalpre.filter.InvalidFilterException;
import retrievalpre.filter.MetadataFilter;
import retrievalpre.filter.MetadataFilterParser;
import retrievalpre.query.NormalizedQuery;
import retrievalpre.query.QueryNormalizer;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** The pre-retrieval flow: validate the filter, normalize the question, search within the tenant's scope. */
public class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);

    // Same rule as the tenant folder names accepted by ingest-static.
    private static final Pattern TENANT = Pattern.compile("_shared|[a-z0-9][a-z0-9_-]{0,62}");

    private static final int MAX_LIMIT = 100;
    private static final Pattern LIMIT = Pattern.compile("[1-9][0-9]{0,2}");
    // At most nine digits, so the value always fits in an int (same rule as integer filter values).
    private static final Pattern VERSION = Pattern.compile("[1-9][0-9]{0,8}");

    private final VectorStore vectorStore;
    private final QueryNormalizer normalizer;
    private final MetadataFilterParser parser;
    private final int topK;
    private final double similarityThreshold;

    public SearchService(VectorStore vectorStore, QueryNormalizer normalizer, MetadataFilterParser parser,
                         int topK, double similarityThreshold) {
        this.vectorStore = vectorStore;
        this.normalizer = normalizer;
        this.parser = parser;
        this.topK = topK;
        this.similarityThreshold = similarityThreshold;
    }

    /**
     * @param tenant  null means only the shared documents
     * @param filters values of the {@code filter} parameters; null or blank means no filter
     */
    public SearchResponse search(String question, String tenant, List<String> filters) {
        return search(question, tenant, filters, null);
    }

    /**
     * @param limit most chunks to return, 1 to 100; null means the configured top-k
     */
    public SearchResponse search(String question, String tenant, List<String> filters, String limit) {
        return search(question, tenant, filters, limit, null);
    }

    /**
     * @param version which version of each document to search, from 1; null means the latest (S2-T2), unless the
     *                filter itself names {@code version} or {@code is_latest}
     */
    public SearchResponse search(String question, String tenant, List<String> filters, String limit,
                                 String version) {
        // All are checked before anything is sent to the model or the database.
        String scope = tenant(tenant);
        int size = limit(limit);
        Integer wantedVersion = version(version);
        Optional<MetadataFilter> filter = parser.parse(filters);
        NormalizedQuery query = normalizer.normalize(question);

        SearchRequest request = SearchRequest.builder()
                .query(query.normalized())
                .topK(size)
                .similarityThreshold(similarityThreshold)
                .filterExpression(FilterExpressions.scoped(scope, filter, wantedVersion))
                .build();
        List<Document> found;
        try {
            found = vectorStore.similaritySearch(request);
        } catch (RuntimeException e) {
            log.error("Search failed for tenant {}", scope, e);
            throw new SearchUnavailableException(e);
        }

        String shownFilter = filter.map(MetadataFilter::describe).orElse(null);
        String versions = FilterExpressions.describeVersions(filter, wantedVersion);
        log.info("Search done: tenant={} versions={} filter={} results={}", scope, versions,
                shownFilter == null ? "none" : "\"" + QueryNormalizer.forLog(shownFilter) + "\"", found.size());
        List<SearchResponse.Hit> hits = found.stream()
                .map(d -> new SearchResponse.Hit(d.getId(), d.getScore(), d.getText(), d.getMetadata()))
                .toList();
        return new SearchResponse(query.original(), query.normalized(), scope, shownFilter, versions, hits);
    }

    private static Integer version(String version) {
        if (version == null) {
            return null;
        }
        if (!VERSION.matcher(version).matches()) {
            throw new InvalidFilterException("Parameter 'version' must be a whole number from 1 up");
        }
        return Integer.valueOf(version);
    }

    private int limit(String limit) {
        if (limit == null) {
            return topK;
        }
        if (!LIMIT.matcher(limit).matches() || Integer.parseInt(limit) > MAX_LIMIT) {
            throw new InvalidFilterException("Parameter 'limit' must be a number from 1 to " + MAX_LIMIT);
        }
        return Integer.parseInt(limit);
    }

    private static String tenant(String tenant) {
        if (tenant == null) {
            return FilterExpressions.SHARED_TENANT;
        }
        if (!TENANT.matcher(tenant).matches()) {
            throw new InvalidFilterException("Invalid tenant: use lower-case letters, digits, '-' or '_'");
        }
        return tenant;
    }
}
