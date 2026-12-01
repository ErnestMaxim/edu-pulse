package retrievalpre.query;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Adversarial input must finish under a time limit. The length cap is raised far above the production
 * default, so the test measures the patterns themselves and not only the cap.
 */
class QueryNormalizerRedosTest {

    private static final int SIZE = 100_000;
    private static final Duration LIMIT = Duration.ofSeconds(2);

    private final QueryNormalizer normalizer = new QueryNormalizer(true, true, 2_000_000);

    static Stream<String> adversarialInputs() {
        return Stream.of(
                // A long run that fails at the very end is the classic trap for a "[?]+$" pattern.
                "?".repeat(SIZE) + "x",
                "? ".repeat(SIZE / 2) + "x",
                " ".repeat(SIZE) + "x",
                "please ".repeat(SIZE / 7) + "x",
                "te rog, ".repeat(SIZE / 8) + "x",
                "please" + ",".repeat(SIZE) + "x",
                "hello " + " ".repeat(SIZE) + "x",
                "can you please ".repeat(SIZE / 15) + "?",
                "poți să ".repeat(SIZE / 8) + "x",
                "​".repeat(SIZE) + "x",
                "please " + "!".repeat(SIZE));
    }

    @ParameterizedTest(name = "input {index}")
    @MethodSource("adversarialInputs")
    void finishesUnderTheTimeLimit(String input) {
        assertTimeoutPreemptively(LIMIT, () -> normalizer.normalize(input));
    }
}
