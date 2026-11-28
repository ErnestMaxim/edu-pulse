package ingeststatic.chunk;

/**
 * One chunk, ready to embed.
 *
 * @param index        position in the document, from 0
 * @param text         chunk text; starts with the overlap copied from the end of the previous chunk
 * @param page         page where the text starts
 * @param pageEnd      page where the text ends
 * @param sectionPath  heading trail, for example {@code CHAPTER III > Article 17 Right to erasure}
 * @param tokens       token count of {@code text}
 * @param overlapChars length of the leading overlap (an exact suffix of the previous chunk's text)
 */
public record Chunk(int index, String text, int page, int pageEnd, String sectionPath, int tokens,
                    int overlapChars) {
}
