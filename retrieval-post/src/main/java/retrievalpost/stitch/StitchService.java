package retrievalpost.stitch;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import retrievalpost.retrieval.Candidates.Hit;
import retrievalpost.stitch.ChunkSource.DocumentVersion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.ToIntFunction;

/**
 * Adds to each hit the chunks next to it, merges consecutive chunks into blocks without the repeated text and
 * keeps the whole context within a token budget. Hits are placed first, in rank order; neighbors then fill what
 * is left, nearest first and best hit first.
 */
public class StitchService {

    private static final Logger log = LoggerFactory.getLogger(StitchService.class);

    private final ChunkSource source;
    private final ToIntFunction<String> tokens;
    private final int budget;
    private final int neighbors;

    public StitchService(ChunkSource source, ToIntFunction<String> tokens, int budget, int neighbors) {
        if (budget < 1 || neighbors < 0 || neighbors > 5) {
            throw new IllegalArgumentException(
                    "Need token budget >= 1 and neighbors from 0 to 5, got " + budget + " and " + neighbors);
        }
        this.source = source;
        this.tokens = tokens;
        this.budget = budget;
        this.neighbors = neighbors;
    }

    /**
     * @param chunkIndexes the chunks merged into this block, in order; empty if the hit has no position metadata
     * @param hitIds       the search hits inside this block, best first
     */
    public record Block(String docId, Integer version, List<Integer> chunkIndexes, List<String> hitIds, int tokens,
                        String text) {
    }

    /**
     * @param blocks           ordered by their best hit
     * @param droppedHitIds    hits that did not fit in the budget
     * @param neighborsMissing true if neighbors could not be read from the store
     */
    public record Context(List<Block> blocks, int tokens, int tokenBudget, List<String> droppedHitIds,
                          boolean neighborsMissing) {
    }

    private record Position(DocumentVersion document, int index) {
    }

    /** Chunks chosen so far from one document version, or a single hit without a position. */
    private static final class Group {
        private final DocumentVersion document;
        private final NavigableMap<Integer, String> chunks = new TreeMap<>();
        private final Map<Integer, String> hitAt = new HashMap<>();
        private final Map<String, Integer> rank = new HashMap<>();

        private Group(DocumentVersion document) {
            this.document = document;
        }
    }

    /** @param hits in rank order, best first */
    public Context stitch(List<Hit> hits) {
        Map<Object, Group> groups = new LinkedHashMap<>();
        List<Position> placed = new ArrayList<>();
        List<String> dropped = new ArrayList<>();

        for (int rank = 0; rank < hits.size(); rank++) {
            Hit hit = hits.get(rank);
            Position position = position(hit);
            Object key = position == null ? hit.id() : position.document();
            int index = position == null ? 0 : position.index();
            boolean created = !groups.containsKey(key);
            Group group = groups.computeIfAbsent(key,
                    k -> new Group(position == null ? null : position.document()));
            String before = group.chunks.put(index, hit.text() == null ? "" : hit.text());
            group.hitAt.put(index, hit.id());
            group.rank.put(hit.id(), rank);
            if (before == null && total(groups) > budget) {
                group.hitAt.remove(index);
                group.rank.remove(hit.id());
                group.chunks.remove(index);
                if (created) {
                    groups.remove(key);
                }
                dropped.add(hit.id());
                continue;
            }
            if (position != null) {
                placed.add(position);
            }
        }

        boolean missing = addNeighbors(groups, placed);

        List<Block> blocks = blocks(groups);
        int used = blocks.stream().mapToInt(Block::tokens).sum();
        log.info("Stitched {} hits into {} blocks, {} of {} tokens, {} dropped", hits.size(), blocks.size(), used,
                budget, dropped.size());
        return new Context(blocks, used, budget, dropped, missing);
    }

    /** @return true if the store failed, so the context holds the hits only */
    private boolean addNeighbors(Map<Object, Group> groups, List<Position> placed) {
        Map<DocumentVersion, Set<Integer>> wanted = new LinkedHashMap<>();
        for (Position p : placed) {
            for (int i = Math.max(0, p.index() - neighbors); i <= p.index() + neighbors; i++) {
                if (!groups.get(p.document()).chunks.containsKey(i)) {
                    wanted.computeIfAbsent(p.document(), d -> new TreeSet<>()).add(i);
                }
            }
        }
        Map<DocumentVersion, Map<Integer, String>> stored = new HashMap<>();
        try {
            wanted.forEach((document, indexes) -> stored.put(document, source.fetch(document, indexes)));
        } catch (RuntimeException e) {
            log.warn("Neighbors could not be read; returning the hits without them", e);
            return true;
        }
        for (int distance = 1; distance <= neighbors; distance++) {
            for (Position p : placed) {
                for (int side : new int[]{-1, 1}) {
                    Group group = groups.get(p.document());
                    int index = p.index() + side * distance;
                    String text = stored.getOrDefault(p.document(), Map.of()).get(index);
                    // Only next to a chunk already chosen: a gap would not be a neighbor.
                    if (text == null || group.chunks.containsKey(index) || !group.chunks.containsKey(index - side)) {
                        continue;
                    }
                    group.chunks.put(index, text);
                    if (total(groups) > budget) {
                        group.chunks.remove(index);
                    }
                }
            }
        }
        return false;
    }

    private int total(Map<Object, Group> groups) {
        return blocks(groups).stream().mapToInt(Block::tokens).sum();
    }

    private List<Block> blocks(Map<Object, Group> groups) {
        List<Ranked> out = new ArrayList<>();
        for (Group group : groups.values()) {
            List<Integer> run = new ArrayList<>();
            for (int index : group.chunks.keySet()) {
                if (!run.isEmpty() && index != run.getLast() + 1) {
                    out.add(ranked(group, run));
                    run = new ArrayList<>();
                }
                run.add(index);
            }
            if (!run.isEmpty()) {
                out.add(ranked(group, run));
            }
        }
        return out.stream().sorted(Comparator.comparingInt(Ranked::rank)).map(Ranked::block).toList();
    }

    private record Ranked(int rank, Block block) {
    }

    private Ranked ranked(Group group, List<Integer> run) {
        StringBuilder text = new StringBuilder(group.chunks.get(run.getFirst()));
        for (int i = 1; i < run.size(); i++) {
            String previous = group.chunks.get(run.get(i - 1));
            String next = group.chunks.get(run.get(i));
            int repeated = Overlap.length(previous, next);
            if (repeated == 0) {
                text.append('\n');
            }
            text.append(next.substring(repeated));
        }
        List<String> hitIds = run.stream()
                .map(group.hitAt::get)
                .filter(id -> id != null)
                .sorted(Comparator.comparing(group.rank::get))
                .toList();
        int best = hitIds.stream().mapToInt(group.rank::get).min().orElse(Integer.MAX_VALUE);
        String merged = text.toString();
        Block block = new Block(group.document == null ? null : group.document.docId(),
                group.document == null ? null : group.document.version(),
                group.document == null ? List.of() : List.copyOf(run), hitIds, tokens.applyAsInt(merged), merged);
        return new Ranked(best, block);
    }

    private static Position position(Hit hit) {
        Map<String, Object> m = hit.metadata();
        if (m != null && m.get("doc_id") instanceof String docId && m.get("tenant_id") instanceof String tenant
                && m.get("version") instanceof Number version && m.get("chunk_index") instanceof Number index) {
            return new Position(new DocumentVersion(docId, tenant, version.intValue()), index.intValue());
        }
        return null;
    }
}
