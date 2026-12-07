package retrievalpost.rerank;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RerankServiceTest {

    private static final List<String> CANDIDATES = List.of("a", "b", "c", "d", "e");

    private RerankService service;

    @AfterEach
    void close() {
        if (service != null) {
            service.close();
        }
    }

    private RerankService.Outcome<String> run(Reranker reranker, List<String> candidates, boolean enabled) {
        service = new RerankService(reranker, 3, Duration.ofMillis(300));
        return service.rerank("question", candidates, Function.identity(), enabled);
    }

    private static Reranker scores(double... values) {
        return (query, texts) -> IntStream.range(0, values.length)
                .mapToObj(i -> new Reranker.Score(i, values[i]))
                .toList();
    }

    private static List<String> items(RerankService.Outcome<String> outcome) {
        return outcome.results().stream().map(RerankService.Ranked::item).toList();
    }

    @Test
    void reordersByScoreAndReturnsExactlyTopK() {
        var outcome = run(scores(0.1, 0.9, 0.2, 0.8, 0.7), CANDIDATES, true);

        assertThat(items(outcome)).containsExactly("b", "d", "e");
        assertThat(outcome.results()).extracting(RerankService.Ranked::originalIndex).containsExactly(1, 3, 4);
        assertThat(outcome.results()).extracting(RerankService.Ranked::score).containsExactly(0.9, 0.8, 0.7);
        assertThat(outcome.reranked()).isTrue();
        assertThat(outcome.fallbackReason()).isNull();
    }

    @Test
    void equalScoresKeepTheSearchOrder() {
        assertThat(items(run(scores(0.5, 0.5, 0.5, 0.5, 0.5), CANDIDATES, true))).containsExactly("a", "b", "c");
    }

    @Test
    void keepsTheOriginalOrderWhenTheRerankerThrows() {
        var outcome = run((query, texts) -> {
            throw new IllegalStateException("boom");
        }, CANDIDATES, true);

        assertThat(items(outcome)).containsExactly("a", "b", "c");
        assertThat(outcome.reranked()).isFalse();
        assertThat(outcome.fallbackReason()).isEqualTo("reranker unavailable");
        assertThat(outcome.results()).extracting(RerankService.Ranked::score).containsOnlyNulls();
    }

    @Test
    void keepsTheOriginalOrderWhenTheRerankerIsTooSlow() {
        var outcome = run((query, texts) -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of();
        }, CANDIDATES, true);

        assertThat(items(outcome)).containsExactly("a", "b", "c");
        assertThat(outcome.reranked()).isFalse();
        assertThat(outcome.millis()).isLessThan(3_000);
    }

    @Test
    void keepsTheOriginalOrderWhenScoresDoNotMatchTheCandidates() {
        Reranker duplicated = (query, texts) -> texts.stream().map(t -> new Reranker.Score(0, 1.0)).toList();

        assertThat(run(duplicated, CANDIDATES, true).reranked()).isFalse();
        service.close();
        assertThat(items(run(scores(0.1, 0.9), CANDIDATES, true))).containsExactly("a", "b", "c");
    }

    @Test
    void doesNotCallTheRerankerWhenDisabled() {
        var outcome = run((query, texts) -> {
            throw new AssertionError("called");
        }, CANDIDATES, false);

        assertThat(items(outcome)).containsExactly("a", "b", "c");
        assertThat(outcome.fallbackReason()).isNull();
    }

    @Test
    void returnsFewerThanTopKWhenThereAreFewerCandidates() {
        assertThat(items(run(scores(0.1, 0.9), List.of("a", "b"), true))).containsExactly("b", "a");
    }
}
