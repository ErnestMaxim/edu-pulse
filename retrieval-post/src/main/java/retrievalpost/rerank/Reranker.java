package retrievalpost.rerank;

import java.util.List;

/** Scores how well each text answers a query. Implement this to change the rerank provider (S4-T1). */
public interface Reranker {

    /**
     * @return one score per text, in any order; a higher score means more relevant
     * @throws RuntimeException if the provider cannot answer
     */
    List<Score> score(String query, List<String> texts);

    /**
     * @param index position of the text in the list that was scored
     */
    record Score(int index, double score) {
    }
}
