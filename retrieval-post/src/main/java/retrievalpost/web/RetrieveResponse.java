package retrievalpost.web;

import retrievalpost.stitch.StitchService;

import java.util.List;
import java.util.Map;

/**
 * @param versions       which document versions were searched, as retrieval-pre reports it
 * @param reranked       false if the results are in the order of the vector search
 * @param model          reranker model and revision, as configured
 * @param fallbackReason set when reranking was asked for but failed
 * @param candidates     how many chunks the search returned (at most top-N)
 * @param context        the results with their neighbor chunks, merged and within the token budget (S4-T2)
 */
public record RetrieveResponse(String original, String normalized, String tenant, String filter, String versions,
                               boolean reranked,
                               String model, String fallbackReason, int candidates, long rerankMillis,
                               List<Result> results, StitchService.Context context) {

    /**
     * @param originalRank position in the vector search, from 1
     */
    public record Result(String id, String text, Map<String, Object> metadata, Double vectorScore,
                         Double rerankScore, int originalRank) {
    }
}
