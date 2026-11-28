package ingeststatic.chunk;

import java.util.List;

/**
 * A structural unit of a document.
 *
 * @param type     heading, paragraph or table
 * @param text     the text; for a table, its rows joined by new lines
 * @param rows     for a table, one entry per row (a table is only ever split between rows)
 * @param level    for a heading, 1 (chapter, title, part, annex) to 4 (deep numbered section)
 * @param page     page where the block starts
 * @param pageEnd  page where the block ends
 */
public record Block(Type type, String text, List<String> rows, int level, int page, int pageEnd) {

    public enum Type { HEADING, PARAGRAPH, TABLE }

    public static Block heading(String text, int level, int page) {
        return new Block(Type.HEADING, text, List.of(), level, page, page);
    }

    public static Block paragraph(String text, int page, int pageEnd) {
        return new Block(Type.PARAGRAPH, text, List.of(), 0, page, pageEnd);
    }

    public static Block table(List<String> rows, int page, int pageEnd) {
        return new Block(Type.TABLE, String.join("\n", rows), List.copyOf(rows), 0, page, pageEnd);
    }
}
