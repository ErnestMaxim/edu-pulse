package ingestdynamic.extract;

import ingestcore.chunk.Block;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns cleaned HTML into the blocks the structure-aware chunker expects: {@code h1–h6} become headings (h4 and
 * deeper share level 4), tables become one row per line with cells separated by {@code " | "}, list items
 * become {@code "- "} paragraphs, and every other block-level element becomes a paragraph. Inline elements
 * ({@code a}, {@code strong}, {@code code}…) are merged into the text around them.
 *
 * <p>Web pages have no pages, so every block is on page 1.
 */
public final class HtmlBlocks {

    private static final int PAGE = 1;
    private static final Pattern SPACES = Pattern.compile("[\\s\\u00A0\\u2007\\u202F]+");

    private final List<Block> blocks = new ArrayList<>();
    private final StringBuilder inline = new StringBuilder();

    private HtmlBlocks() {
    }

    public static List<Block> of(Element root) {
        HtmlBlocks b = new HtmlBlocks();
        b.walk(root);
        b.flush();
        return b.blocks;
    }

    private void walk(Element parent) {
        for (Node node : parent.childNodes()) {
            if (node instanceof TextNode t) {
                inline.append(t.getWholeText());
            } else if (node instanceof Element e) {
                element(e);
            }
        }
    }

    private void element(Element e) {
        switch (e.normalName()) {
            case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                flush();
                String text = normalize(e.text());
                if (!text.isEmpty()) {
                    int level = Math.min(e.normalName().charAt(1) - '0', 4);
                    blocks.add(Block.heading(text, level, PAGE));
                }
            }
            case "table" -> {
                flush();
                table(e);
            }
            case "pre" -> {
                flush();
                String code = Normalizer.normalize(e.wholeText().strip(), Normalizer.Form.NFC);
                if (!code.isEmpty()) {
                    blocks.add(Block.paragraph(code, PAGE, PAGE));
                }
            }
            case "li" -> {
                flush();
                inline.append("- ");
                walk(e);
                flush();
            }
            case "br" -> inline.append(' ');
            case "img" -> inline.append(' ');
            default -> {
                if (e.isBlock()) {
                    flush();
                    walk(e);
                    flush();
                } else {
                    walk(e);
                }
            }
        }
    }

    private void table(Element table) {
        List<String> rows = new ArrayList<>();
        for (Element tr : table.select("tr")) {
            if (tr.closest("table") != table) {
                continue; // a nested table is read with its own rows
            }
            List<String> cells = new ArrayList<>();
            for (Element cell : tr.children()) {
                if (cell.is("td, th")) {
                    cells.add(normalize(cell.text()));
                }
            }
            String row = String.join(" | ", cells).strip();
            if (!row.replace("|", "").isBlank()) {
                rows.add(row);
            }
        }
        if (!rows.isEmpty()) {
            blocks.add(Block.table(rows, PAGE, PAGE));
        }
    }

    private void flush() {
        String text = normalize(inline.toString());
        inline.setLength(0);
        if (!text.isEmpty() && !text.equals("-")) {
            blocks.add(Block.paragraph(text, PAGE, PAGE));
        }
    }

    /** Collapses whitespace and applies Unicode NFC, so "e" + combining accent and "é" are the same text. */
    static String normalize(String s) {
        return Normalizer.normalize(SPACES.matcher(s).replaceAll(" ").strip(), Normalizer.Form.NFC);
    }
}
