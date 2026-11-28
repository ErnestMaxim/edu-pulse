package ingeststatic.chunk;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructureAwareChunkerTest {

    private static final int SIZE = 120;
    private static final int OVERLAP = 20;
    private final JTokkitTokenCountEstimator tokens = new JTokkitTokenCountEstimator();
    private final StructureAwareChunker chunker = new StructureAwareChunker(SIZE, OVERLAP, 10);

    private static List<Block> regulation(int articles) {
        List<Block> blocks = new ArrayList<>();
        blocks.add(Block.heading("CHAPTER I General provisions", 1, 1));
        for (int a = 1; a <= articles; a++) {
            int page = 1 + a / 3;
            blocks.add(Block.heading("Article " + a, 3, page));
            blocks.add(Block.paragraph("(1) Under article " + a + " the faculty shall publish the examination "
                    + "calendar at least thirty days before the session. Students are informed in writing.", page, page));
            blocks.add(Block.paragraph("(2) Students may contest a grade within five working days. The appeal "
                    + "committee decides within ten days.", page, page));
        }
        return blocks;
    }

    @Test
    void chunksRespectSizeAndAreIndexedInOrder() {
        List<Chunk> chunks = chunker.chunk(regulation(8));
        assertThat(chunks).hasSizeGreaterThan(3);
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).index()).isEqualTo(i);
            assertThat(chunks.get(i).tokens()).isLessThanOrEqualTo(SIZE);
            assertThat(tokens.estimate(chunks.get(i).text())).isEqualTo(chunks.get(i).tokens());
        }
    }

    @Test
    void overlapIsAnExactSuffixOfThePreviousChunk() {
        List<Chunk> chunks = chunker.chunk(regulation(8));
        assertThat(chunks.getFirst().overlapChars()).isZero();
        for (int i = 1; i < chunks.size(); i++) {
            Chunk c = chunks.get(i);
            String overlap = c.text().substring(0, c.overlapChars());
            assertThat(overlap).isNotBlank();
            assertThat(chunks.get(i - 1).text()).endsWith(overlap);
            assertThat(tokens.estimate(overlap)).isLessThanOrEqualTo(OVERLAP);
        }
    }

    @Test
    void headingIsNeverTheLastUnitAndSectionPathFollowsHeadings() {
        List<Chunk> chunks = chunker.chunk(regulation(8));
        for (Chunk c : chunks) {
            String lastBlock = c.text().substring(c.text().lastIndexOf("\n\n") + 2);
            assertThat(lastBlock).doesNotStartWith("Article").doesNotStartWith("CHAPTER");
        }
        assertThat(chunks.getFirst().sectionPath()).isEqualTo("CHAPTER I General provisions");
        assertThat(chunks).anySatisfy(c -> assertThat(c.sectionPath()).matches("CHAPTER I General provisions > Article \\d+"));
    }

    @Test
    void tableIsSplitOnlyBetweenRows() {
        List<String> rows = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            rows.add("Record type " + i + "     Retention " + i + " years     Owner office " + i);
        }
        List<Chunk> chunks = chunker.chunk(List.of(Block.heading("Annex 1", 1, 1), Block.table(rows, 1, 2)));
        assertThat(chunks).hasSizeGreaterThan(1);
        for (Chunk c : chunks) {
            String body = c.text().substring(c.overlapChars()).strip();
            for (String line : body.split("\n")) {
                if (!line.isBlank() && !line.startsWith("Annex")) {
                    assertThat(rows).as("row intact in chunk %d", c.index()).contains(line);
                }
            }
        }
    }

    @Test
    void overLongParagraphIsSplitBetweenSentences() {
        StringBuilder p = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            p.append("Sentence number ").append(i).append(" describes one obligation of the controller. ");
        }
        List<Chunk> chunks = chunker.chunk(List.of(Block.paragraph(p.toString().strip(), 1, 1)));
        assertThat(chunks).hasSizeGreaterThan(2);
        for (Chunk c : chunks) {
            assertThat(c.tokens()).isLessThanOrEqualTo(SIZE);
            assertThat(c.text()).endsWith("controller.");
        }
    }

    @Test
    void sameInputGivesSameChunks() {
        assertThat(chunker.chunk(regulation(5))).isEqualTo(chunker.chunk(regulation(5)));
    }

    @Test
    void smallDocumentIsOneChunkWithoutOverlap() {
        List<Chunk> chunks = chunker.chunk(List.of(Block.heading("Article 1", 3, 1),
                Block.paragraph("Short text.", 1, 1)));
        assertThat(chunks).singleElement().satisfies(c -> {
            assertThat(c.text()).isEqualTo("Article 1\n\nShort text.");
            assertThat(c.overlapChars()).isZero();
        });
    }

    @Test
    void rejectsOverlapNotSmallerThanSize() {
        assertThatThrownBy(() -> new StructureAwareChunker(100, 100, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
