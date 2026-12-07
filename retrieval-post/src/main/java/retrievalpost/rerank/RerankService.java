package retrievalpost.rerank;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * Reorders the candidates of a search and keeps the best {@code topK}. It never fails a request: if the
 * reranker errors, is too slow or answers nonsense, the original order is kept and cut to {@code topK}.
 */
public class RerankService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RerankService.class);

    private final Reranker reranker;
    private final int topK;
    private final Duration timeout;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public RerankService(Reranker reranker, int topK, Duration timeout) {
        if (topK <= 0 || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("top-k and timeout must be positive");
        }
        this.reranker = reranker;
        this.topK = topK;
        this.timeout = timeout;
    }

    /**
     * @param originalIndex position before reranking, from 0
     * @param score         the reranker's score, or null if the original order was kept
     */
    public record Ranked<T>(T item, int originalIndex, Double score) {
    }

    /**
     * @param reranked       false if the original order was kept
     * @param fallbackReason why reranking failed; null if it worked or was not asked for
     * @param millis         time spent waiting for the reranker
     */
    public record Outcome<T>(List<Ranked<T>> results, boolean reranked, String fallbackReason, long millis) {
    }

    /**
     * @param candidates in the order the search returned them
     * @param text       the text of a candidate that the reranker reads
     * @param enabled    false returns the original order, for comparison
     */
    public <T> Outcome<T> rerank(String query, List<T> candidates, Function<T, String> text, boolean enabled) {
        if (!enabled || candidates.isEmpty()) {
            return new Outcome<>(original(candidates), false, null, 0);
        }
        List<String> texts = candidates.stream().map(text).toList();
        long start = System.nanoTime();
        Future<List<Reranker.Score>> future = executor.submit(() -> reranker.score(query, texts));
        String failure;
        try {
            List<Reranker.Score> scores = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            long millis = elapsed(start);
            check(scores, texts.size());
            // Equal scores keep the order of the search.
            List<Ranked<T>> best = scores.stream()
                    .sorted(Comparator.comparingDouble(Reranker.Score::score).reversed()
                            .thenComparingInt(Reranker.Score::index))
                    .limit(topK)
                    .map(s -> new Ranked<>(candidates.get(s.index()), s.index(), s.score()))
                    .toList();
            log.info("Reranked {} candidates to {} in {} ms", texts.size(), best.size(), millis);
            return new Outcome<>(best, true, null, millis);
        } catch (TimeoutException e) {
            future.cancel(true);
            failure = "no answer within " + timeout.toMillis() + " ms";
        } catch (ExecutionException e) {
            failure = e.getCause().getClass().getSimpleName() + ": " + e.getCause().getMessage();
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            failure = "interrupted";
        } catch (IllegalStateException e) {
            failure = e.getMessage();
        }
        long millis = elapsed(start);
        log.warn("Reranking failed after {} ms; keeping the original order. Reason: {}", millis, failure);
        // The caller gets a fixed text: the cause may name internal hosts.
        return new Outcome<>(original(candidates), false, "reranker unavailable", millis);
    }

    private <T> List<Ranked<T>> original(List<T> candidates) {
        return IntStream.range(0, Math.min(topK, candidates.size()))
                .mapToObj(i -> new Ranked<>(candidates.get(i), i, (Double) null))
                .toList();
    }

    private static void check(List<Reranker.Score> scores, int expected) {
        if (scores == null || scores.size() != expected) {
            throw new IllegalStateException("expected " + expected + " scores, got "
                    + (scores == null ? "none" : scores.size()));
        }
        List<Integer> indexes = scores.stream().map(Reranker.Score::index).sorted().toList();
        if (!indexes.equals(IntStream.range(0, expected).boxed().toList())
                || scores.stream().anyMatch(s -> !Double.isFinite(s.score()))) {
            throw new IllegalStateException("the scores do not match the candidates");
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
