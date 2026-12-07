package ingestdynamic.extract;

import ingestcore.chunk.Block;

import java.util.List;
import java.util.stream.Collectors;

/**
 * The readable content of a web page or Markdown file, as blocks for the chunker.
 *
 * @param title  page title, or {@code null} when none was found
 * @param blocks headings, paragraphs and tables in reading order; all on page 1
 */
public record ExtractedDocument(String title, List<Block> blocks) {

    public ExtractedDocument {
        blocks = List.copyOf(blocks);
    }

    /** All block texts, one per line. Used for the content checksum and in tests. */
    public String text() {
        return blocks.stream().map(Block::text).collect(Collectors.joining("\n"));
    }
}
