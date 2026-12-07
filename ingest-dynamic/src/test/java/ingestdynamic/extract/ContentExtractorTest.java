package ingestdynamic.extract;

import ingestcore.chunk.Block;
import ingestcore.chunk.Block.Type;
import ingestdynamic.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ContentExtractorTest {

    private final ContentExtractor extractor = new ContentExtractor();

    @Test
    void savedPageLosesNavigationFooterCookieBannerAndOtherBoilerplate() {
        ExtractedDocument doc = extractor.html(Fixtures.text("boilerplate-page.html"), "https://www.example.edu/exams");

        assertThat(doc.text())
                .doesNotContain("NAV LINK", "HEADER LOGO", "BREADCRUMB", "Skip to main content")
                .doesNotContain("FOOTER", "Copyright")
                .doesNotContain("COOKIE BANNER", "Accept all cookies")
                .doesNotContain("SIDEBAR", "SHARE ON SOCIAL MEDIA")
                .doesNotContain("TRACKING SCRIPT", "INLINE SCRIPT", "HIDDEN TEXT", "position: fixed");
        assertThat(doc.text())
                .contains("Regulation on Examinations")
                .contains("This regulation sets the rules for written and oral examinations in all bachelor and"
                        + " master programmes.")
                .contains("Students may contest a grade within five working days.");
    }

    @Test
    void mainContentKeepsItsStructure() {
        ExtractedDocument doc = extractor.html(Fixtures.text("boilerplate-page.html"), "https://www.example.edu/exams");

        assertThat(doc.title()).isEqualTo("Regulation on Examinations");
        List<Block> headings = doc.blocks().stream().filter(b -> b.type() == Type.HEADING).toList();
        assertThat(headings).extracting(Block::text).containsExactly("Regulation on Examinations",
                "Article 1 Examination calendar", "Article 2 Grading");
        assertThat(headings).extracting(Block::level).containsExactly(1, 2, 2);
        assertThat(doc.blocks()).filteredOn(b -> b.type() == Type.TABLE).singleElement()
                .satisfies(t -> assertThat(t.rows()).containsExactly("Grade | Meaning", "10 | Excellent",
                        "5 | Minimum pass"));
        assertThat(doc.blocks()).extracting(Block::text)
                .contains("- Regular session in January and June.", "- Re-examination session in September.");
        assertThat(doc.blocks()).allSatisfy(b -> assertThat(b.page()).isEqualTo(1));
    }

    @Test
    void withoutMainOrArticleTheBodyIsKeptAndTheTitleComesFromTheTitleTag() {
        String html = """
                <html><head><title>Plain page</title></head><body>
                <nav>Menu</nav>
                <div class="container"><p>Only paragraph.</p></div>
                <footer>Footer</footer>
                </body></html>""";

        ExtractedDocument doc = extractor.html(html, "https://example.org/");

        assertThat(doc.text()).isEqualTo("Only paragraph.");
        assertThat(doc.title()).isEqualTo("Plain page");
    }

    @Test
    void consentBannerMarkedOnlyByRoleIsRemoved() {
        String html = """
                <body><main><p>Content.</p></main>
                <div role="dialog" aria-label="Privacy"><p>We value your privacy</p></div>
                <div class="gdpr-notice">GDPR notice</div></body>""";

        assertThat(extractor.html(html, "https://example.org/").text()).isEqualTo("Content.");
    }

    @Test
    void markdownBecomesHeadingsParagraphsAndTables() {
        String md = """
                ---
                title: Getting started
                sidebar_position: 1
                ---
                # Install

                Run the **installer** and follow the steps.

                ## Options

                | Option | Default |
                |--------|---------|
                | port   | 8080    |

                - first item
                - second item

                ```bash
                ./install.sh --yes
                ```

                <script>alert("x")</script>
                <details><summary>More</summary>Hidden details text.</details>
                """;

        ExtractedDocument doc = extractor.markdown(md);

        assertThat(doc.title()).isEqualTo("Getting started");
        assertThat(doc.text()).doesNotContain("sidebar_position", "alert");
        assertThat(doc.blocks()).extracting(Block::type, Block::text).containsSubsequence(
                org.assertj.core.groups.Tuple.tuple(Type.HEADING, "Install"),
                org.assertj.core.groups.Tuple.tuple(Type.PARAGRAPH, "Run the installer and follow the steps."),
                org.assertj.core.groups.Tuple.tuple(Type.HEADING, "Options"),
                org.assertj.core.groups.Tuple.tuple(Type.TABLE, "Option | Default\nport | 8080"),
                org.assertj.core.groups.Tuple.tuple(Type.PARAGRAPH, "- first item"),
                org.assertj.core.groups.Tuple.tuple(Type.PARAGRAPH, "- second item"),
                org.assertj.core.groups.Tuple.tuple(Type.PARAGRAPH, "./install.sh --yes"));
        assertThat(doc.text()).contains("Hidden details text.");
    }

    @Test
    void markdownWithoutFrontMatterTakesTheFirstHeadingAsTitle() {
        assertThat(extractor.markdown("Intro line.\n\n## Usage\n\nText.").title()).isEqualTo("Usage");
    }

    @Test
    void charsetComesFromTheMetaTagWhenTheHeaderHasNoneAndTextIsNfc() {
        byte[] latin = "<html><head><meta charset=\"windows-1252\"></head><body><p>Rectors’ café</p></body></html>"
                .getBytes(java.nio.charset.Charset.forName("windows-1252"));
        assertThat(extractor.html(latin, null, "https://example.org/").text()).isEqualTo("Rectors’ café");

        // "e" followed by a combining acute accent becomes the single character "é".
        assertThat(extractor.html("<p>Réseau</p>", "https://example.org/").text()).isEqualTo("Réseau");
    }
}
