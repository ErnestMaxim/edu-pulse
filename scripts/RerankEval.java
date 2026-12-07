// Compares retrieval with and without reranking on a golden set (S4-T1, docs/reranker.md).
// Run from the repository root with the stack up and the sample set ingested:
//     java scripts/RerankEval.java
// Options: --base-url http://localhost:8080  --golden eval/mini-golden.json  --doc docs/reranker.md
//          --top-n 20  --repeat 3
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class RerankEval {

    static final String START = "<!-- results:start -->";
    static final String END = "<!-- results:end -->";
    static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    record Expected(String docId, List<String> phrases) {
    }

    record Item(String id, String question, String tenant, List<Expected> expected) {
    }

    /** Metrics of one question: share of expected entries found, and the rank of the first match (0 = none). */
    record Measure(double recallAt1, double recallAtK, int firstRank) {
    }

    record Call(Map<String, Object> body, long millis) {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new LinkedHashMap<>();
        options.put("--base-url", "http://localhost:8080");
        options.put("--golden", "eval/mini-golden.json");
        options.put("--doc", "docs/reranker.md");
        options.put("--top-n", "20");
        options.put("--repeat", "3");
        for (int i = 0; i < args.length; i += 2) {
            if (!options.containsKey(args[i]) || i + 1 >= args.length) {
                fail("Unknown or incomplete option: " + args[i]);
            }
            options.put(args[i], args[i + 1]);
        }
        String base = options.get("--base-url").replaceAll("/+$", "");
        int topN = Integer.parseInt(options.get("--top-n"));
        int repeat = Math.max(1, Integer.parseInt(options.get("--repeat")));
        List<Item> items = load(Path.of(options.get("--golden")));

        // Warm-up: the first call pays for connections and model loading.
        get(base + "/retrieval-post/retrieve?" + query(items.getFirst()) + "&rerank=true");

        List<Measure> before = new ArrayList<>();
        List<Measure> after = new ArrayList<>();
        List<Long> rerankMillis = new ArrayList<>();
        List<Long> plainTotal = new ArrayList<>();
        List<Long> rerankedTotal = new ArrayList<>();
        List<String> neverRetrieved = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        String model = "unknown";
        int k = 0;
        int fewest = Integer.MAX_VALUE;

        for (Item item : items) {
            String url = base + "/retrieval-post/retrieve?" + query(item) + "&rerank=";
            Call plain = null;
            Call reranked = null;
            for (int run = 0; run < repeat; run++) {
                plain = get(url + "false");
                reranked = get(url + "true");
                if (!Boolean.TRUE.equals(reranked.body().get("reranked"))) {
                    fail(item.id() + ": the results were not reranked (" + reranked.body().get("fallbackReason")
                            + "). Check 'docker compose logs reranker retrieval-post' and RERANK_ENABLED.");
                }
                plainTotal.add(plain.millis());
                rerankedTotal.add(reranked.millis());
                rerankMillis.add(((Number) reranked.body().get("rerankMillis")).longValue());
            }
            model = String.valueOf(reranked.body().get("model"));
            fewest = Math.min(fewest, ((Number) reranked.body().get("candidates")).intValue());
            k = Math.max(k, list(reranked.body().get("results")).size());

            Measure b = measure(item, list(plain.body().get("results")));
            Measure a = measure(item, list(reranked.body().get("results")));
            before.add(b);
            after.add(a);

            List<Object> pool = list(get(base + "/retrieval-pre/search?" + query(item) + "&limit=" + topN)
                    .body().get("results"));
            Measure inPool = measure(item, pool);
            if (inPool.firstRank() == 0) {
                neverRetrieved.add(item.id());
            }
            rows.add("| " + item.id() + " | " + rank(inPool.firstRank()) + " | " + rank(b.firstRank()) + " | "
                    + rank(a.firstRank()) + " |");
        }

        if (k == 0) {
            fail("No results at all. Is the sample set ingested? Is SIMILARITY_THRESHOLD too high?");
        }

        double mrrBefore = mean(before.stream().map(m -> reciprocal(m.firstRank())).toList());
        double mrrAfter = mean(after.stream().map(m -> reciprocal(m.firstRank())).toList());
        double r1Before = mean(before.stream().map(Measure::recallAt1).toList());
        double r1After = mean(after.stream().map(Measure::recallAt1).toList());
        double rkBefore = mean(before.stream().map(Measure::recallAtK).toList());
        double rkAfter = mean(after.stream().map(Measure::recallAtK).toList());
        boolean improved = mrrAfter > mrrBefore + 1e-9 || rkAfter > rkBefore + 1e-9;

        StringBuilder out = new StringBuilder();
        out.append("Measured ").append(LocalDate.now()).append(": ").append(items.size())
                .append(" questions, top-N ").append(topN).append(", top-k ").append(k)
                .append(", model `").append(model).append("`.\n\n");
        out.append("| Metric | Without reranking | With reranking |\n|---|---|---|\n");
        out.append(row("MRR@" + k, mrrBefore, mrrAfter));
        out.append(row("recall@1", r1Before, r1After));
        out.append(row("recall@" + k, rkBefore, rkAfter));
        out.append("\n| Latency (").append(rerankMillis.size()).append(" calls) | Median ms | p95 ms |\n|---|---|---|\n");
        out.append(latency("Added by the reranker", rerankMillis));
        out.append(latency("Whole request, without reranking", plainTotal));
        out.append(latency("Whole request, with reranking", rerankedTotal));
        out.append("\nRank of the first expected chunk (`-` means not there):\n\n");
        out.append("| Question | In the top-N candidates | Without reranking | With reranking |\n|---|---|---|---|\n");
        rows.forEach(r -> out.append(r).append('\n'));
        out.append("\nImprovement in MRR or recall@").append(k).append(": **").append(improved ? "yes" : "no")
                .append("**.\n");
        if (!neverRetrieved.isEmpty()) {
            out.append("\nExpected chunk not among the candidates (wrong phrase, document not ingested, or a miss ")
                    .append("of the vector search): ").append(String.join(", ", neverRetrieved)).append(".\n");
        }
        if (fewest < topN) {
            out.append("\nNote: some questions got only ").append(fewest).append(" candidates instead of ")
                    .append(topN).append(". A high SIMILARITY_THRESHOLD leaves the reranker little to choose from.\n");
        }

        System.out.println(out);
        write(Path.of(options.get("--doc")), out.toString());
    }

    // ---------- measuring ----------

    static Measure measure(Item item, List<Object> results) {
        int first = 0;
        int at1 = 0;
        int atK = 0;
        for (Expected expected : item.expected()) {
            for (int i = 0; i < results.size(); i++) {
                if (matches(expected, map(results.get(i)))) {
                    atK++;
                    if (i == 0) {
                        at1++;
                    }
                    if (first == 0 || i + 1 < first) {
                        first = i + 1;
                    }
                    break;
                }
            }
        }
        double n = item.expected().size();
        return new Measure(at1 / n, atK / n, first);
    }

    static boolean matches(Expected expected, Map<String, Object> hit) {
        if (!expected.docId().equals(map(hit.get("metadata")).get("doc_id"))) {
            return false;
        }
        String text = fold(String.valueOf(hit.get("text")));
        return expected.phrases().stream().anyMatch(p -> text.contains(fold(p)));
    }

    /** Lower case, no diacritics, single spaces: PDF text differs in exactly these. */
    static String fold(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .replaceAll("[\\s\\p{Z}]+", " ")
                .toLowerCase(Locale.ROOT)
                .trim();
    }

    static double reciprocal(int rank) {
        return rank == 0 ? 0 : 1.0 / rank;
    }

    static double mean(List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    static String rank(int rank) {
        return rank == 0 ? "-" : String.valueOf(rank);
    }

    static String row(String name, double before, double after) {
        return String.format(Locale.ROOT, "| %s | %.3f | %.3f |%n", name, before, after).replace("\r", "");
    }

    static String latency(String name, List<Long> millis) {
        List<Long> sorted = millis.stream().sorted().toList();
        long median = sorted.get((sorted.size() - 1) / 2);
        long p95 = sorted.get((int) Math.ceil(sorted.size() * 0.95) - 1);
        return "| " + name + " | " + median + " | " + p95 + " |\n";
    }

    static void write(Path doc, String results) throws IOException {
        String text = Files.exists(doc) ? Files.readString(doc) : "# Reranker\n";
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String block = START + nl + results.replace("\n", nl) + END;
        int start = text.indexOf(START);
        int end = text.indexOf(END);
        String updated = start >= 0 && end > start
                ? text.substring(0, start) + block + text.substring(end + END.length())
                : text + nl + block + nl;
        Files.writeString(doc, updated);
        System.out.println("Written to " + doc);
    }

    // ---------- HTTP and input ----------

    static String query(Item item) {
        return "q=" + URLEncoder.encode(item.question(), StandardCharsets.UTF_8)
                + "&tenant=" + URLEncoder.encode(item.tenant(), StandardCharsets.UTF_8);
    }

    static Call get(String url) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).build();
        long start = System.nanoTime();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (response.statusCode() != 200) {
                fail("HTTP " + response.statusCode() + " from " + url + ": " + response.body());
            }
            return new Call(map(Json.parse(response.body())), millis);
        } catch (IOException e) {
            fail("Cannot reach " + url + " (" + e + "). Is the stack up?");
            return null;
        }
    }

    static List<Item> load(Path golden) throws IOException {
        List<Item> items = new ArrayList<>();
        for (Object entry : list(Json.parse(Files.readString(golden)))) {
            Map<String, Object> m = map(entry);
            List<Expected> expected = list(m.get("expected")).stream()
                    .map(RerankEval::map)
                    .map(e -> new Expected((String) e.get("doc_id"),
                            list(e.get("contains")).stream().map(String::valueOf).toList()))
                    .toList();
            if (m.get("id") == null || m.get("question") == null || expected.isEmpty()) {
                fail("Every golden entry needs id, question and expected: " + m);
            }
            items.add(new Item((String) m.get("id"), (String) m.get("question"),
                    (String) m.getOrDefault("tenant", "_shared"), expected));
        }
        if (items.isEmpty()) {
            fail("The golden set is empty: " + golden);
        }
        return items;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) {
        return o instanceof List<?> l ? (List<Object>) l : List.of();
    }

    static void fail(String message) {
        System.err.println(message);
        System.exit(1);
    }

    /** Just enough JSON reading to run this file without any library. */
    static final class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s;
        }

        static Object parse(String text) {
            Json json = new Json(text.startsWith("﻿") ? text.substring(1) : text);
            Object value = json.value();
            json.space();
            if (json.i < json.s.length()) {
                throw new IllegalArgumentException("Text after the JSON value at position " + json.i);
            }
            return value;
        }

        private Object value() {
            space();
            char c = peek();
            if (c == '{') {
                i++;
                Map<String, Object> map = new LinkedHashMap<>();
                while (!take('}')) {
                    space();
                    String key = string();
                    expect(':');
                    map.put(key, value());
                    if (!take(',')) {
                        expect('}');
                        break;
                    }
                }
                return map;
            }
            if (c == '[') {
                i++;
                List<Object> list = new ArrayList<>();
                while (!take(']')) {
                    list.add(value());
                    if (!take(',')) {
                        expect(']');
                        break;
                    }
                }
                return list;
            }
            if (c == '"') {
                return string();
            }
            for (String word : List.of("true", "false", "null")) {
                if (s.startsWith(word, i)) {
                    i += word.length();
                    return word.equals("null") ? null : Boolean.valueOf(word);
                }
            }
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            return Double.valueOf(s.substring(start, i));
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (peek() != '"') {
                char c = s.charAt(i++);
                if (c != '\\') {
                    b.append(c);
                    continue;
                }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> {
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> b.append(e);
                }
            }
            i++;
            return b.toString();
        }

        private void space() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        private char peek() {
            if (i >= s.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            return s.charAt(i);
        }

        private boolean take(char c) {
            space();
            if (peek() == c) {
                i++;
                return true;
            }
            return false;
        }

        private void expect(char c) {
            if (!take(c)) {
                throw new IllegalArgumentException("Expected '" + c + "' at position " + i);
            }
        }
    }
}
