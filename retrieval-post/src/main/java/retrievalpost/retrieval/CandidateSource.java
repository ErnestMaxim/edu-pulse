package retrievalpost.retrieval;

import org.springframework.util.MultiValueMap;

/** Where the candidates to rerank come from. */
public interface CandidateSource {

    /**
     * @param params {@code q}, {@code tenant} and {@code filter}, passed on unchanged
     * @param limit  how many candidates to ask for (top-N)
     * @throws SearchRejectedException    the request was not accepted (a 4xx answer)
     * @throws SearchUnavailableException the search could not be reached or failed
     */
    Candidates search(MultiValueMap<String, String> params, int limit);
}
