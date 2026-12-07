# Static ingestion (Story 1, `ingest-static`)

S1-T1 ingests PDFs from the resource folder end to end: validate, parse, chunk with overlap, embed,
store in pgvector with the full metadata schema. S1-T2 adds the [update process](#update-process): a changed
file is detected by checksum and its chunks are replaced atomically.

## Resource folder

The folder is mounted read-only at `/data/resources` (`APP_RESOURCES_PATH`). Its layout encodes the tenant and
the document category:

```
resources/<tenant>/<category>/[sub/folders/]<file>.pdf
```

| Part | Allowed values |
| :--- | :--- |
| `<tenant>` | lower-case `a-z 0-9 - _`, or `_shared` for documents that apply to every tenant |
| `<category>` | `external_regulation`, `accreditation_standard`, `internal_policy`, `audit_report` |

A file outside this layout, a non-PDF, an empty, oversized, encrypted or corrupt PDF, or a PDF without
extractable text (a scan) is **rejected with a clear message and nothing is stored** for it. The rest of the run
continues. Hidden files (names starting with `.`) and `README*` files are skipped without a report entry.

`scripts/fetch-samples.ps1` puts the public sample set in place (see [Sample set](#sample-set)).

## Running it

| Call | Effect |
| :--- | :--- |
| `POST /ingest` | Scans the whole folder, one file at a time. Returns a report: counts plus one entry per file. |
| `POST /ingest/file?path=upt/internal_policy/x.pdf` | Ingests one file. `422` if it is rejected, `400` for a path outside the folder. |
| `GET /ingest/manifest` | What is stored: doc_id, tenant, category, checksum, version, embedding model, chunk count. |

Through the gateway, prefix the path with `/ingest-static`. Only one run happens at a time; a second call
gets `409`. Set `APP_INGEST_ON_STARTUP=true` to run a scan when the service starts.

### Postman

`postman/` holds a collection with these calls, plus two expected rejections, each with test scripts. It also
holds a `EduPulse local` environment: `baseUrl` = `http://localhost:8080/ingest-static`, `filePath` = the file
for "Ingest one file". In Postman, **Import** both files, select the environment, and run the requests (or
**Run collection**). The stack has to be running.

Each file ends with one of these statuses:

| Status | Meaning |
| :--- | :--- |
| `INGESTED` | New document, chunks stored |
| `UNCHANGED` | SHA-256 equals the checksum on the stored chunks: nothing parsed, nothing written |
| `UPDATED` | Content differs from the stored version: the old chunks were replaced by the new ones in one transaction. `previousChunks` is the old count, `chunks` the new one |
| `FAILED` | Rejected or failed, with the reason. Nothing written; a previously stored version is kept (the message says so) |

## Configuration

| Property | Environment variable | Default | Meaning |
| :--- | :--- | :--- | :--- |
| `app.resources.path` | `APP_RESOURCES_PATH` | `./resources` | Root of the resource folder |
| `app.chunk.size` | `APP_CHUNK_SIZE` | `800` | Maximum tokens per chunk, overlap included |
| `app.chunk.overlap` | `APP_CHUNK_OVERLAP` | `100` | Maximum tokens repeated from the end of the previous chunk (must be smaller than the size) |
| `app.chunk.min-tokens` | `APP_CHUNK_MIN_TOKENS` | `50` | A last chunk smaller than this is merged into the previous one when it fits |
| `app.ingest.max-file-mb` | `APP_INGEST_MAX_FILE_MB` | `100` | Larger files are rejected before parsing |
| `app.ingest.on-startup` | `APP_INGEST_ON_STARTUP` | `false` | Scan the folder at startup |
| `app.manifest.enabled` | `APP_MANIFEST_ENABLED` | `true` | Keep the `ingest_manifest` table |
| `spring.ai.openai.embedding.options.model` | `EMBEDDING_MODEL` | `text-embedding-3-small` | Embedding model, also stored on every chunk |
| `spring.ai.vectorstore.pgvector.dimensions` | `EMBEDDING_DIMENSIONS` | `1536` | Must match the embedding model; changing the model means re-indexing |

In `docker-compose.yml` the chunk settings come from `CHUNK_SIZE` and `CHUNK_OVERLAP` in `.env`.

Token counts use `cl100k_base` (JTokkit, through Spring AI's `JTokkitTokenCountEstimator`), the tokenizer of the
OpenAI embedding models. 800 tokens is roughly 3,000 characters of English text.

## Chunk metadata

| Field | Example | Meaning |
| :--- | :--- | :--- |
| `doc_id` | `upt/internal_policy/regulament-examene.pdf` | Normalized relative path (forward slashes, NFC, lower case). Stable when the content changes |
| `version` | `1` | Document version: 1, then +1 each time the file is replaced by the update process (only the latest is stored for static files) |
| `source` | `Regulament-Examene.pdf` | File name as in the folder |
| `page` | `12` | Page where the chunk's text starts (1-based) |
| `page_end` | `13` | Page where it ends |
| `chunk_index` | `0` | Position in the document, from 0; consecutive chunks overlap |
| `checksum` | `9f86d08…` | SHA-256 of the file (hex) |
| `tenant_id` | `upt` / `_shared` | From the folder |
| `doc_category` | `INTERNAL_POLICY` | From the folder |
| `title` | `Regulation on Examinations` | PDF title metadata, or the file name without extension |
| `section_path` | `CHAPTER III > Article 17 Right to erasure` | Headings in effect where the chunk's new content starts (empty before the first heading) |
| `language` | `ro` / `en` | Heuristic: diacritics and function words |
| `embedding_model` | `text-embedding-3-small` | Model that produced the embedding |
| `ingested_at` | `2026-11-28T10:00:00Z` | When the document was stored |
| `is_latest` | `true` | Always `true` for static files, which are replaced. Remote sources keep older versions with `false` (S2-T2, [dynamic-ingestion.md](dynamic-ingestion.md#versioning-s2-t2)) |
| `valid_from` | `2026-11-28T10:00:00Z` | When this version became the current one |

Retrieval searches only `is_latest=true` chunks unless a version is asked for. Chunks stored before S2-T2 are
given `is_latest=true` and `valid_from = ingested_at` when the service starts.

Chunk ids are `UUID.nameUUIDFromBytes(doc_id | checksum | chunk_index)`: the same content always produces the
same ids. A changed file produces new ids.

## How a PDF becomes chunks

1. **Validate.** The file must sit in the layout above and start with `%PDF-` (within the first 1 KB). PDFBox must
   open it, and it must have pages and allow text extraction.
2. **Read** (`ColumnAwarePdfReader`). Text and positions come from PDFBox, the engine under Spring AI's PDF
   readers. We do not use Spring AI's `PagePdfDocumentReader` / `ParagraphPdfDocumentReader` output directly
   because measurements on real documents showed two problems:
   * both read a page as one full-width region, so a two-column page comes out with the columns interleaved on
     every line;
   * their layout stripper snaps characters to a 4 pt grid. With small fonts, narrow glyphs collide and are lost:
     on the ENQA ESG 2015 PDF, "quality" became "qualiy" and "information" became "informaton".

   Instead the reader:
   * finds a column gutter from word positions, then reads full-width bands as they are and two-column bands left
     column first;
   * rebuilds lines with single spaces, padding wide gaps so table cells line up;
   * marks paragraph breaks from line spacing;
   * drops running headers and footers (same text at the same edge position on at least half of the pages, digits
     ignored; headings are never dropped);
   * ignores text outside the visible page;
   * expands ligatures.
3. **Parse** (`BlockParser`) into headings, paragraphs and tables:
   * headings in English and Romanian: `CHAPTER`/`CAPITOLUL`, `TITLE`/`TITLUL`, `PART`/`PARTEA`, `ANNEX`/`ANEXA`,
     `SECTION`/`SECȚIUNEA`, `Article`/`Articolul`/`Art.`, `Standard`, and numbered headings like `2.3 Scope`;
   * Romanian inline articles such as `Art. 5. - (1) …` are split into heading and paragraph;
   * enumerated items `(1)`, `a)`, `1.`, `-` start new paragraphs, and lines are joined and de-hyphenated;
   * a paragraph that does not end a sentence continues on the next page;
   * table rows are runs of lines whose cell gaps line up;
   * table-of-contents lines (dot leaders and a page number) are dropped.
4. **Chunk** (`StructureAwareChunker`):
   * chunks are at most `size` tokens, overlap included;
   * whole blocks are packed together. A paragraph that does not fit is split between sentences, a table only
     between rows;
   * a heading never ends a chunk, and a new chunk starts at a heading once the current one is half full;
   * every chunk after the first starts with an **exact suffix** of the previous chunk (up to `overlap` tokens,
     sentence-aligned when possible). Neighbour stitching (S4-T2) can then remove it by suffix/prefix matching.
5. **Embed**, outside any database transaction (`ChunkStore.embed` calls the embedding model directly).
6. **Store** in one short transaction (`ChunkStore.replace`): delete the document's old chunks (none for a new
   document), insert the new ones with their embeddings, upsert the manifest row. A failure while embedding or
   inserting leaves nothing behind. See [Update process](#update-process).

## Update process

Static files are **replaced**, not versioned side by side. Remote sources keep their old versions instead
(S2-T2, [dynamic-ingestion.md](dynamic-ingestion.md#versioning-s2-t2)).
For each file, the service compares the SHA-256 of the file with the `checksum` on the document's stored chunks:

| Stored chunks | Checksum | What happens | Log line |
| :--- | :--- | :--- | :--- |
| none | – | Ingested as version 1 | `ingested <doc_id> [n chunks, …]` |
| present | equal | Nothing parsed, embedded or written | `skipped (unchanged) <doc_id> [n chunks, version v]` |
| present | different | Parsed, chunked, embedded, then replaced as version v+1 | `updated <doc_id> [old -> new chunks, version v -> v+1]` |
| any | – | Any step fails | `failed <doc_id>: <reason>; previous version v kept (n chunks)` |

The slow work (parse, chunk, embed) runs **before** the transaction. Only then, in one transaction:

1. `pg_advisory_xact_lock(hashtext(doc_id))` serializes writers of the same document, also across service
   instances.
2. The stored checksum is read again. If another writer changed it since the run started, the update fails with
   "was changed by another update" and nothing is written.
3. `DELETE` every chunk of the `doc_id`, batch `INSERT` the new chunks (id, content, metadata, embedding), upsert
   the `ingest_manifest` row.

Why this is safe:

* **A crash or error while embedding** happens before the transaction starts: the old chunks are untouched.
* **A failed insert** (for example a vector of the wrong dimension) rolls the whole transaction back, including
  the delete.
* **Readers** run under PostgreSQL's default `READ COMMITTED` isolation. Each query sees a snapshot taken when it
  starts, and the delete and the inserts become visible together at commit. A query therefore sees the complete
  old version or the complete new one, never a mix and never an empty result. Readers are not blocked by the
  update.

`PgVectorStore.add` cannot be used for this, because it always calls the embedding model itself; `PgChunkStore`
writes the rows to the same table with plain JDBC. The table and its HNSW index are still created by
`PgVectorStore`.

Tests: `IngestionServiceTest` (changed, unchanged, failure while embedding, failure while replacing, concurrent
change) and `PgChunkStoreIntegrationTest` against a real pgvector database (replacement with the expected count,
embedding failure, insert failure rolled back, and a reader thread that queries during a slowed-down update and
never sees an empty or mixed result). The integration tests need Docker and are skipped without it.

## Sample set

| File | Category | Covers | How to get it |
| :--- | :--- | :--- | :--- |
| `_shared/accreditation_standard/esg-2015.pdf` | `ACCREDITATION_STANDARD` | Numbered standards, small fonts, ligatures, wrap-around cover | `scripts/fetch-samples.ps1` downloads it from enqa.eu |
| `_shared/external_regulation/gdpr-ro.pdf` | `EXTERNAL_REGULATION` | **Two-column** Official Journal layout, Romanian, articles | Manual: EUR-Lex answers scripted downloads with a bot challenge. Open `https://eur-lex.europa.eu/legal-content/RO/TXT/PDF/?uri=CELEX:32016R0679` in a browser and save it here |
| `_shared/external_regulation/ai-act-en.pdf` | `EXTERNAL_REGULATION` | Two-column, annexes, **tables** in annexes | Manual, same way: `https://eur-lex.europa.eu/legal-content/EN/TXT/PDF/?uri=OJ:L_202401689` |
| `<tenant>/internal_policy/*.pdf` | `INTERNAL_POLICY` | Romanian `Art. N. - (1)` style, tables | A public university regulation (exam rules, ethics code) |

PDFs are not committed: they belong to their publishers, and `.gitignore` excludes `resources/**/*.pdf`. EU
legal texts may be reused with attribution. The ENQA document is free to download and is used here for
internal testing.

The automated tests use generated fixtures instead (`TestPdfs`): a two-column page, a table, a multi-page
regulation with running headers, and corrupt and non-PDF files.

## Tests

`mvn -pl ingest-core,ingest-static -am test`

The reading, chunking and storage classes live in the `ingest-core` module, which `ingest-dynamic` also uses
for remote PDFs and web pages ([dynamic-ingestion.md](dynamic-ingestion.md)). Their tests live there too.

* `IngestionServiceTest`:
  * the sample regulation gives exactly 12 chunks with complete metadata;
  * ingesting twice gives the same count and no new writes;
  * corrupt, renamed-text, `.txt` and misplaced files fail with clear messages and nothing stored;
  * one bad file does not stop the batch.
* `PgChunkStoreIntegrationTest`:
  * the same flow against a real `pgvector/pgvector:pg16` container (Testcontainers);
  * plus "embedding fails → no rows". **Skipped when Docker is not running.**
* `ColumnAwarePdfReaderTest`, `BlockParserTest`, `StructureAwareChunkerTest`, `PdfLoaderTest`, `SourcePathTest`
  cover the individual steps.
