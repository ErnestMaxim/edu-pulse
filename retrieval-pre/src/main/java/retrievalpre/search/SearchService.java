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
        // Both are checked before anything is sent to the model or the database.
        String scope = tenant(tenant);
        Optional<MetadataFilter> filter = parser.parse(filters);
        NormalizedQuery query = normalizer.normalize(question);

        SearchRequest request = SearchRequest.builder()
                .query(query.normalized())
                .topK(topK)
                .similarityThreshold(similarityThreshold)
                .filterExpression(FilterExpressions.scoped(scope, filter))
                .build();
        List<Document> found;
        try {
            found = vectorStore.similaritySearch(request);
        } catch (RuntimeException e) {
            log.error("Search failed for tenant {}", scope, e);
            throw new SearchUnavailableException(e);
        }

        String shownFilter = filter.map(MetadataFilter::describe).orElse(null);
        log.info("Search done: tenant={} filter={} results={}", scope,
                shownFilter == null ? "none" : "\"" + QueryNormalizer.forLog(shownFilter) + "\"", found.size());
        List<SearchResponse.Hit> hits = found.stream()
                .map(d -> new SearchResponse.Hit(d.getId(), d.getScore(), d.getText(), d.getMetadata()))
                .toList();
        return new SearchResponse(query.original(), query.normalized(), scope, shownFilter, hits);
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
