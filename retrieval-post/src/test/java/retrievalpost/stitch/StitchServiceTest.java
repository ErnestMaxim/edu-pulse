package retrievalpost.stitch;

import org.junit.jupiter.api.Test;
import retrievalpost.retrieval.Candidates.Hit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Tokens are counted as characters here, so budgets are exact. */
class StitchServiceTest {

    // Each chunk starts with the end of the one before it.
    private static final String C0 = "Alpha opening sentence. First shared words.";
    private static final String C1 = "First shared words. Middle part. Second shared words.";
    private static final String C2 = "Second shared words. Closing sentence.";
    private static final String WHOLE =
            "Alpha opening sentence. First shared words. Middle part. Second shared words. Closing sentence.";

    private static final ChunkSource STORE = (document, indexes) -> {
        Map<Integer, String> all = document.docId().equals("single") ? Map.of(0, C0) : Map.of(0, C0, 1, C1, 2, C2);
        Map<Integer, String> found = new HashMap<>(all);
        found.keySet().retainAll(indexes);
        return found;
    };

    private static Hit hit(String doc, int version, int index, String text) {
        return new Hit(doc + version + "-" + index, 0.9, text,
                Map.of("doc_id", doc, "tenant_id", "_shared", "version", version, "chunk_index", index));
    }

    private static StitchService.Context stitch(ChunkSource store, int budget, Hit... hits) {
        return new StitchService(store, String::length, budget, 1).stitch(List.of(hits));
    }

    @Test
    void middleChunkGetsBothNeighborsWithTheOverlapOnce() {
        var context = stitch(STORE, 1000, hit("doc", 1, 1, C1));

        assertThat(context.blocks()).singleElement().satisfies(block -> {
            assertThat(block.chunkIndexes()).containsExactly(0, 1, 2);
            assertThat(block.text()).isEqualTo(WHOLE);
        });
        assertThat(context.tokens()).isEqualTo(WHOLE.length());
    }

    @Test
    void firstChunkHasOnlyTheNextNeighbor() {
        assertThat(stitch(STORE, 1000, hit("doc", 1, 0, C0)).blocks().getFirst().chunkIndexes()).containsExactly(0, 1);
    }

    @Test
    void lastChunkHasOnlyThePreviousNeighbor() {
        assertThat(stitch(STORE, 1000, hit("doc", 1, 2, C2)).blocks().getFirst().chunkIndexes()).containsExactly(1, 2);
    }

    @Test
    void singleChunkDocumentStaysAsItIs() {
        assertThat(stitch(STORE, 1000, hit("single", 1, 0, C0)).blocks().getFirst().text()).isEqualTo(C0);
    }

    @Test
    void closeHitsBecomeOneBlock() {
        var context = stitch(STORE, 1000, hit("doc", 1, 2, C2), hit("doc", 1, 0, C0));

        assertThat(context.blocks()).singleElement().satisfies(block -> {
            assertThat(block.text()).isEqualTo(WHOLE);
            assertThat(block.hitIds()).containsExactly("doc1-2", "doc1-0");
        });
    }

    @Test
    void neverMergesAcrossDocumentsOrVersions() {
        ChunkSource empty = (document, indexes) -> Map.of();

        var context = stitch(empty, 1000, hit("a", 1, 0, C0), hit("b", 1, 1, C1), hit("a", 2, 1, C1));

        assertThat(context.blocks()).hasSize(3);
    }

    @Test
    void budgetGoesToTheHighestRankedHitsFirst() {
        var context = stitch(STORE, C1.length() + 5, hit("doc", 1, 1, C1), hit("single", 1, 0, C0));

        assertThat(context.blocks()).singleElement().satisfies(b -> assertThat(b.text()).isEqualTo(C1));
        assertThat(context.droppedHitIds()).containsExactly("single1-0");
        assertThat(context.tokens()).isLessThanOrEqualTo(context.tokenBudget());
    }

    @Test
    void budgetSmallerThanOneChunkGivesAnEmptyContext() {
        var context = stitch(STORE, 5, hit("doc", 1, 1, C1));

        assertThat(context.blocks()).isEmpty();
        assertThat(context.droppedHitIds()).containsExactly("doc1-1");
    }

    @Test
    void aMissingNeighborIsSkipped() {
        ChunkSource onlyNext = (document, indexes) -> Map.of(2, C2);

        assertThat(stitch(onlyNext, 1000, hit("doc", 1, 1, C1)).blocks().getFirst().chunkIndexes())
                .containsExactly(1, 2);
    }

    @Test
    void aFailingStoreLeavesTheHits() {
        ChunkSource broken = (document, indexes) -> {
            throw new IllegalStateException("down");
        };

        var context = stitch(broken, 1000, hit("doc", 1, 1, C1));

        assertThat(context.neighborsMissing()).isTrue();
        assertThat(context.blocks().getFirst().text()).isEqualTo(C1);
    }
}
