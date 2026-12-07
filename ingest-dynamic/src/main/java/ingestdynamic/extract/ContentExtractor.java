package ingestdynamic.extract;

import ingestcore.chunk.Block;
import org.commonmark.Extension;
import org.commonmark.ext.front.matter.YamlFrontMatterExtension;
import org.commonmark.ext.front.matter.YamlFrontMatterVisitor;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.util.List;

/** Extracts readable content from HTML pages and Markdown files. */
public class ContentExtractor {

    private static final List<Extension> MARKDOWN_EXTENSIONS =
            List.of(TablesExtension.create(), YamlFrontMatterExtension.create());

    private final Parser markdownParser = Parser.builder().extensions(MARKDOWN_EXTENSIONS).build();
    // Raw HTML in Markdown (<details>, <img>, <div align>) is rendered and then cleaned like a web page, so
    // scripts and the like are dropped. Only the text is kept; the HTML is never served to anyone.
    private final HtmlRenderer markdownRenderer = HtmlRenderer.builder().extensions(MARKDOWN_EXTENSIONS).build();

    /**
     * Cleans a web page and returns its main content. The title is the first {@code h1} of the main content,
     * else the {@code <title>} of the page.
     */
    public ExtractedDocument html(String html, String baseUri) {
        return html(Jsoup.parse(html, baseUri));
    }

    /**
     * Same as {@link #html(String, String)} for raw bytes. With {@code charset == null} the charset is detected
     * from a byte order mark or {@code <meta charset>}, UTF-8 otherwise.
     */
    public ExtractedDocument html(byte[] body, Charset charset, String baseUri) {
        try {
            return html(Jsoup.parse(new ByteArrayInputStream(body), charset == null ? null : charset.name(), baseUri));
        } catch (IOException e) {
            throw new UncheckedIOException(e); // not thrown for an in-memory stream
        }
    }

    private ExtractedDocument html(Document doc) {
        String pageTitle = HtmlBlocks.normalize(doc.title());
        Element main = HtmlCleaner.mainContent(doc);
        List<Block> blocks = HtmlBlocks.of(main);
        return new ExtractedDocument(firstHeading(blocks, 1, pageTitle), blocks);
    }

    /**
     * Converts Markdown (with GitHub tables and YAML front matter) to blocks. The title is the front matter
     * {@code title}, else the first heading.
     */
    public ExtractedDocument markdown(String markdown) {
        Node root = markdownParser.parse(markdown);
        YamlFrontMatterVisitor frontMatter = new YamlFrontMatterVisitor();
        root.accept(frontMatter);
        Element body = HtmlCleaner.mainContent(Jsoup.parseBodyFragment(markdownRenderer.render(root)));
        List<Block> blocks = HtmlBlocks.of(body);
        List<String> title = frontMatter.getData().getOrDefault("title", List.of());
        String fmTitle = title.isEmpty() ? null : HtmlBlocks.normalize(title.getFirst());
        return new ExtractedDocument(fmTitle != null && !fmTitle.isEmpty() ? fmTitle
                : firstHeading(blocks, 4, null), blocks);
    }

    private static String firstHeading(List<Block> blocks, int maxLevel, String fallback) {
        return blocks.stream()
                .filter(b -> b.type() == Block.Type.HEADING && b.level() <= maxLevel)
                .map(Block::text)
                .findFirst()
                .orElse(fallback == null || fallback.isEmpty() ? null : fallback);
    }
}
