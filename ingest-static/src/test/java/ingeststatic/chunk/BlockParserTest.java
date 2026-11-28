package ingeststatic.chunk;

import ingeststatic.chunk.Block.Type;
import ingeststatic.pdf.ColumnAwarePdfReader.PageText;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BlockParserTest {

    private final BlockParser parser = new BlockParser();

    private List<Block> parse(String... pages) {
        List<PageText> list = new java.util.ArrayList<>();
        for (int i = 0; i < pages.length; i++) {
            list.add(new PageText(i + 1, pages[i]));
        }
        return parser.parse(list);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "CHAPTER III                                   | 1",
            "CAPITOLUL II Dispoziții generale              | 1",
            "TITLUL I                                      | 1",
            "ANNEX III                                     | 1",
            "Anexa nr. 2                                   | 1",
            "Section 2                                     | 2",
            "SECȚIUNEA 1 Admiterea                         | 2",
            "Article 17                                    | 3",
            "Articolul 5                                   | 3",
            "Art. 12                                       | 3",
            "Standard 1.3 Student-centred learning         | 3",
            "2.3 Scope of the audit                        | 3",
            "1 Introduction                                | 2",
            "Part of the requirements are listed below.    | 0",
            "Title IX of the act applies to all institutions that receive federal funds. | 0",
            "The controller shall implement measures.      | 0",
    })
    void recognisesHeadingsInEnglishAndRomanian(String line, int level) {
        assertThat(BlockParser.headingLevel(line.strip())).isEqualTo(level);
    }

    @Test
    void articleHeadingAbsorbsItsShortTitleLine() {
        List<Block> blocks = parse("Article 17\nRight to erasure\n1. The data subject shall have the right.");
        assertThat(blocks.getFirst()).extracting(Block::type, Block::text)
                .containsExactly(Type.HEADING, "Article 17 Right to erasure");
        assertThat(blocks.get(1).text()).isEqualTo("1. The data subject shall have the right.");
    }

    @Test
    void romanianInlineArticleIsSplitIntoHeadingAndParagraph() {
        List<Block> blocks = parse("Art. 5. - (1) Studenții au dreptul să conteste nota obținută la examen în termen de 48 de ore.");
        assertThat(blocks).extracting(Block::type).containsExactly(Type.HEADING, Type.PARAGRAPH);
        assertThat(blocks.get(0).text()).isEqualTo("Art. 5.");
        assertThat(blocks.get(1).text()).startsWith("(1) Studenții au dreptul");
    }

    @Test
    void enumeratedItemsStartNewParagraphsAndWrappedLinesAreJoined() {
        List<Block> blocks = parse("""
                (1) The faculty shall publish
                the calendar.
                (2) Students may contest
                a grade.
                a) in writing;""");
        assertThat(blocks).extracting(Block::text).containsExactly(
                "(1) The faculty shall publish the calendar.", "(2) Students may contest a grade.", "a) in writing;");
    }

    @Test
    void tableOfContentsEntriesAreDropped() {
        List<Block> blocks = parse("Contents\nPart 1: Standards for internal quality assurance .......... 10\n"
                + "Articolul 3 Drepturile studenților …………… 7\n\nPart 1: Standards for internal quality assurance");
        assertThat(blocks).extracting(Block::text)
                .containsExactly("Contents", "Part 1: Standards for internal quality assurance");
    }

    @Test
    void headingWrappedOntoALowerCaseLineIsJoined() {
        List<Block> blocks = parse("Part 1: Standards and guidelines\nfor internal quality assurance\n\nText.");
        assertThat(blocks.getFirst().text()).isEqualTo("Part 1: Standards and guidelines for internal quality assurance");
    }

    @Test
    void numberedHeadingDoesNotSwallowTheNextLine() {
        List<Block> blocks = parse("1.5 Teaching staff\nInstitutions should assure themselves of the competence");
        assertThat(blocks.getFirst().text()).isEqualTo("1.5 Teaching staff");
    }

    @Test
    void hyphenatedLineBreakIsRepaired() {
        assertThat(parse("The regu-\nlation applies.").getFirst().text()).isEqualTo("The regulation applies.");
    }

    @Test
    void tableRowsAreKeptAsOneTableBlock() {
        List<Block> blocks = parse("""
                Retention periods:

                Record type      Retention     Owner
                Exam papers      1 year        Faculty office
                Final grades     Permanent     Registrar

                Records are destroyed under supervision.""");
        assertThat(blocks).extracting(Block::type).containsExactly(Type.PARAGRAPH, Type.TABLE, Type.PARAGRAPH);
        assertThat(blocks.get(1).rows()).hasSize(3).last().asString().startsWith("Final grades");
    }

    @Test
    void sentenceContinuingOnNextPageStaysOneParagraph() {
        List<Block> blocks = parse("The senate approves the", "budget every year.");
        assertThat(blocks).singleElement().satisfies(b -> {
            assertThat(b.text()).isEqualTo("The senate approves the budget every year.");
            assertThat(b.page()).isEqualTo(1);
            assertThat(b.pageEnd()).isEqualTo(2);
        });
    }
}
