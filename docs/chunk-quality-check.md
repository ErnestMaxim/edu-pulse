# Chunk quality check (S1-T1)

Acceptance criterion: *a manual check of 20 random chunks shows no broken or garbled text.*

## How to sample

After ingesting the sample set, take 20 random chunks from the database:

```sql
SELECT metadata->>'doc_id'       AS doc_id,
       metadata->>'chunk_index'  AS chunk,
       metadata->>'page'         AS page,
       metadata->>'section_path' AS section,
       content
FROM vector_store
ORDER BY random()
LIMIT 20;
```

For each chunk, check:
1. Words are complete: no missing letters and no letters split by spaces.
2. Reading order is right, with no interleaved columns.
3. Table rows are whole.
4. No running headers or footers.
5. `section_path` and `page` match the source PDF.

## Pre-check during development: ENQA ESG 2015 (2026-11-28)

The parser and chunker ran on the real ESG 2015 PDF (32 pages, 19 chunks at size 800 and overlap 100). Twenty
chunks were drawn at random (seed 42); with 19 chunks that is every chunk. The embedding step was not involved.

| # | Check | Result |
| :--- | :--- | :--- |
| 1 | Complete words | **Pass** after a fix. The first run, with Spring AI's layout stripper, lost narrow glyphs ("qualiy", "Informaton", "outomes"). The reader now builds lines from PDFBox word positions, and an automated scan of all chunks finds no damaged words. A regression test (`narrowGlyphsAreNotDropped`) covers it |
| 2 | Reading order | **Pass** after a fix. The wrap-around cover put back-cover text, which sits outside the visible page, into page 1. Text outside the crop box is now ignored |
| 3 | Tables | Not applicable: ESG has no tables. Covered by the generated table fixture |
| 4 | Headers and footers | **Pass**. Page numbers removed, body text kept |
| 5 | Section path and page | **Pass** after fixes. Headings typeset as `1.1⇥P olicy` are rejoined, and headings that wrap onto a second line are merged. Table-of-contents lines with dot leaders are dropped |

Remaining minor points (not garbling):
* footnote markers stay inline ("…where appropriate;8");
* the overlap starts mid-sentence when the previous chunk ends with a sentence longer than the overlap budget.

## Final check on the sample set: to do

To be done by a team member once the sample set (including the two-column EUR-Lex PDFs) is ingested into
pgvector. Record the result here:

| Date | Reviewer | Documents | Chunks checked | Problems found |
| :--- | :--- | :--- | :--- | :--- |
| | | | 20 | |
