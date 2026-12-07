# Internet ingestion (Story 2, `ingest-dynamic`)

S2-T1 ingests content from the Internet: web pages, remote PDFs and the Markdown docs of a GitHub
repository. Page boilerplate (navigation, header, footer, sidebars, cookie banners) is removed before
chunking, and every chunk records where and when it was fetched (`source_url`, `fetch_date`).

The parsing, chunking, embedding and storage steps are the same as for static PDFs
([ingestion.md](ingestion.md)). Both services share them through the `ingest-core` library module.

## Running it

| Call | Effect |
| :--- | :--- |
| `POST /ingest/sources` | Ingests a batch of sources, one at a time. Returns a report: counts, plus one entry per document. |

Through the gateway, the path is `/ingest-dynamic/ingest/sources`. Only one batch runs at a time; a second
call gets `409`. An empty batch, or more than `APP_INGEST_MAX_BATCH_SIZE` sources (default 50), gets `400`.

```json
{
  "sources": [
    { "url": "https://www.enqa.eu/esg-standards-and-guidelines-for-quality-assurance-in-the-european-higher-education-area/" },
    { "url": "https://www.enqa.eu/wp-content/uploads/2015/11/ESG_2015.pdf", "category": "accreditation_standard" },
    { "url": "https://github.com/mkdocs/mkdocs", "type": "GITHUB_DOCS", "path": "docs" }
  ]
}
```

| Field | Default | Meaning |
| :--- | :--- | :--- |
| `url` | required | `https` URL of the page, PDF or Markdown file. For `GITHUB_DOCS`, the repository: `https://github.com/<owner>/<repo>` |
| `type` | `AUTO` | `AUTO`, `WEB_PAGE`, `PDF`, `MARKDOWN` or `GITHUB_DOCS` |
| `tenant` | `_shared` | Same rule as the tenant folders of ingest-static |
| `category` | `external_regulation` | `external_regulation`, `accreditation_standard`, `internal_policy`, `audit_report` |
| `ref` | default branch | `GITHUB_DOCS` only: branch, tag or commit |
| `path` | `docs` | `GITHUB_DOCS` only: folder to read; `/` for the whole repository |

`AUTO` decides from the response: `application/pdf` or a `%PDF-` header is a PDF; `text/markdown`, or a `.md`
path served as `text/plain`, is Markdown; `text/html` is a web page. Anything else fails with
`Unsupported content type`.

The answer is `200` even when some sources failed: each document has its own entry with `status`
(`INGESTED`, `UNCHANGED`, `UPDATED`, `FAILED`) and, for a failure, the reason.

### Postman

`postman/edu-pulse-dynamic.postman_collection.json` holds the batch above, a single page, and the error cases,
each with test scripts. Use it with the **EduPulse local** environment.

## Failures do not stop the batch

Each source is handled on its own. When a source fails, the service:
1. logs it at `WARN` as `failed <url>: <reason>`;
2. reports it as `FAILED`;
3. moves on to the next source.

Examples of failures:
* an invalid entry (bad URL, unknown category or type);
* a URL the fetcher refuses (not `https`);
* a timeout or network error;
* a non-2xx status (`HTTP 404`);
* content that can't be read (no text left after cleaning, a "PDF" that is really an HTML login page).

A failed update keeps the previously stored version.

A `GITHUB_DOCS` source becomes one document per Markdown file, and each file succeeds or fails on its own.
If the repository itself cannot be listed, that is one failed entry, and the batch continues.

## Fetching: `SafeFetcher`

All HTTP goes through `ingestdynamic.fetch.SafeFetcher`, so the security controls live in one place:

* **Every URL is checked by a `UrlPolicy`.** This includes each redirect target, so a redirect cannot lead
  somewhere the policy forbids. For now the policy (`HttpsOnlyPolicy`) accepts only absolute `https` URLs
  with a host and no user info.
* **Redirects are followed manually**, at most `max-redirects` (5) times.
* **One deadline (`APP_INGEST_TIMEOUT_SECONDS`, default 30 s) covers the whole request:** connecting, the
  headers and the body. A slow server cannot hang a batch.
* **Extra headers (the GitHub token) go only to the host they were meant for.** They are dropped if a
  redirect leads to another host.
* **Anything but a 2xx response is an error** that names the status.

**S2-T4 plugs in here.** The domain allowlist (`APP_INGEST_ALLOWED_DOMAINS`), private-network blocking (SSRF)
and the download size limit become further `UrlPolicy` checks (combine them with `policy.and(...)`), or a body
limit in `SafeFetcher`. Until then, those settings are read but not enforced.

## Boilerplate cleanup (web pages)

`HtmlCleaner` (Jsoup) applies these steps in order:

1. **Remove elements that never carry content:**
   * `script`, `style`, `noscript`, `template`, `svg`, `iframe`;
   * forms and buttons;
   * `nav`, `aside`, `footer`;
   * elements with the ARIA role `navigation`, `banner`, `contentinfo`, `complementary`, `search`,
     `dialog` or `alertdialog`, or with `aria-modal`.
2. **Remove hidden elements:** `hidden`, `aria-hidden="true"`, inline `display:none` or `visibility:hidden`.
3. **Remove the page `header`.** A `header` inside `main` or `article` is kept, because it usually holds the
   article title.
4. **Remove elements by id or class.** These are elements whose id or class contains one of these words:
   `cookie`, `consent`, `gdpr`, `cmp`, `onetrust`, `cookiebot`, `banner`, `breadcrumb`, `skip-link`, `nav`,
   `navbar`, `menu`, `sidebar`, `share`, `social`, `newsletter`, `popup`, `modal`, `advert`, `ads`. An element
   that contains the main content is never removed this way, so `<body class="has-cookie-banner">` does not
   empty the page.
5. **Keep the main content:** `main` (or `role=main`), else the only `article`, else `body`.

The cleaned HTML becomes blocks for the existing structure-aware chunker (`HtmlBlocks`):
* `h1`–`h6` become headings: `h1` is level 1, `h2` level 2, `h3` level 3, and `h4`–`h6` all level 4;
* each table row becomes one line, with cells separated by `" | "`;
* list items become `- ` paragraphs;
* `pre` blocks keep their line breaks;
* every other block becomes a paragraph.

Whitespace is collapsed and the text is normalized to Unicode NFC. The charset comes from the `Content-Type`
header, else from the page's `<meta charset>`.

**Title:** the first `h1` of the main content, else `<title>`, else the last URL segment.

**Markdown** (GitHub docs, `.md` URLs) is parsed with commonmark-java, including GitHub tables and YAML front
matter. It is rendered to HTML and goes through the same cleaner and block conversion. The front-matter
`title` is used as the title, else the first heading.

**Remote PDFs** go through the exact ingest-static pipeline: `PdfLoader`, `ColumnAwarePdfReader`,
`BlockParser`, then the chunker. Page numbers are kept.

## GitHub repository docs

`GitHubDocs` lists the repository's files with one call to the GitHub REST API
(`/repos/<owner>/<repo>/git/trees/<ref>?recursive=1`), plus one more call to find the default branch when no
`ref` is given. It keeps the `.md` and `.markdown` files under `path`, sorted, at most `APP_GITHUB_MAX_FILES`
(default 200). Each file is downloaded from `raw.githubusercontent.com`.

* `source_url` and `doc_id` use the page a reader would open:
  `https://github.com/<owner>/<repo>/blob/<ref>/<path>`.
* Without a token, the API allows 60 requests per hour per IP address. Listing a repository costs one or two
  requests. Raw file downloads do not count toward that limit.
* Set `GITHUB_TOKEN` to raise the limit to 5000 requests per hour. The token is only sent to the GitHub hosts.

## Metadata

Every chunk has the full schema from [ingestion.md](ingestion.md#chunk-metadata), plus:

| Field | Example | Meaning |
| :--- | :--- | :--- |
| `source_url` | `https://www.enqa.eu/wp-content/uploads/2015/11/ESG_2015.pdf` | URL the content came from, as given |
| `fetch_date` | `2026-12-07T17:51:02Z` | When the response was received, ISO-8601 UTC |

How the existing fields are filled for remote sources:

| Field | Remote source |
| :--- | :--- |
| `doc_id` | **Canonical URL:** lower case, NFC, no fragment, no default port, no trailing slash; the query is kept. The same URL always gives the same id, so a changed page updates its document instead of adding a new one. It is lower case because retrieval lower-cases `doc_id` filters. |
| `source` | Last URL segment, decoded (`ESG_2015.pdf`), else the host |
| `page`, `page_end` | Real pages for a PDF; `1` for web pages and Markdown |
| `checksum` | SHA-256 of the file for a PDF. For web pages and Markdown, SHA-256 of the extracted title and text, so a page whose layout changes but whose content does not (ads, tokens, "rendered at" times) is not embedded again |
| `tenant_id`, `doc_category` | From the request |

## Versioning (S2-T2)

Remote sources are **versioned**; static files are **replaced** (S1-T2). When a remote source changes, the old
chunks stay in the table and retrieval returns only the latest version unless a version is asked for.

| Stored (latest) | Checksum | What happens | `status` / message |
| :--- | :--- | :--- | :--- |
| none | – | Stored as version 1 | `INGESTED` |
| present | equal | Nothing embedded or written; no new version | `UNCHANGED` |
| present | different | Stored as version v+1; version v kept with `is_latest=false` | `UPDATED`, "Added version v+1; version v kept as not latest" |
| any | – | Any step fails | `FAILED`, "...; previous version v kept (n chunks)", still latest |

The checksum is compared with the **latest** version only, so content that changes back to an earlier text
(v1, v2, then v1 again) becomes v3.

Each chunk carries:

| Field | Meaning |
| :--- | :--- |
| `version` | 1, then +1 for each change |
| `is_latest` | `true` on the current version, `false` on kept older ones |
| `valid_from` | When this version became the current one (ISO-8601 UTC) |
| `valid_to` | Only on older versions: when the next version took over |

The write runs in **one transaction** (`ChunkStore.addVersion`), after the embeddings were computed outside it:

1. `pg_advisory_xact_lock(hashtext(doc_id))` serializes writers of the same document; the latest checksum is read
   again, and if another writer changed it the update fails and nothing is written.
2. `UPDATE` the current chunks: `is_latest=false`, `valid_to=now`.
3. Batch `INSERT` the new chunks with `is_latest=true`, `valid_from=now`.
4. Upsert the `ingest_manifest` row (it always describes the latest version).

A failed insert (for example a vector of the wrong size) rolls back step 2 too, so the old version is still
`is_latest=true`. Readers see either the old version or the new one as latest, never both or neither.

Chunk ids for remote sources are `UUID.nameUUIDFromBytes(doc_id | v<version> | checksum | chunk_index)`. The
version is part of the id because old rows stay: without it, content that changes back would reuse the ids of the
kept v1 rows.

Chunks stored before S2-T2 have no `is_latest`. On start-up `PgChunkStore` gives them `is_latest=true` and
`valid_from = ingested_at` (an idempotent `UPDATE` of rows without the field), so they stay visible.

### Querying versions

`/search` (retrieval-pre) and `/retrieve` (retrieval-post) search only `is_latest=true` by default. See
[metadata-filtering.md](metadata-filtering.md#versions-s2-t2):

```
GET /retrieval-pre/search?q=exams                      latest version of every document
GET /retrieval-pre/search?q=exams&version=1            version 1 of every document
GET /retrieval-pre/search?q=exams&version=1&filter=doc_id:eq:https://example.org/rules
```

Remote documents share `vector_store` and `ingest_manifest` with static ones. The table is created by
ingest-static, so start ingest-static first (the compose file already does).

## Configuration

| Variable | Default | Meaning |
| :--- | :--- | :--- |
| `APP_INGEST_TIMEOUT_SECONDS` (`INGEST_TIMEOUT_SECONDS` in `.env`) | `30` | Deadline per request (connect, headers and body). 10 s was too short for the 1 MB ESG PDF from enqa.eu |
| `APP_INGEST_MAX_BATCH_SIZE` | `50` | Most sources per request |
| `APP_INGEST_MAX_SIZE_MB` | `20` | Size limit, enforced from S2-T4 |
| `APP_CHUNK_SIZE`, `APP_CHUNK_OVERLAP`, `APP_CHUNK_MIN_TOKENS` | `800`, `100`, `50` | Same as ingest-static |
| `GITHUB_TOKEN` | empty | Optional GitHub API token |
| `APP_GITHUB_MAX_FILES` | `200` | Most Markdown files per repository |

`app.ingest.https-only` stays `true`. Only the tests turn it off, to use a local plain-HTTP server.

## Tests

Run them with `mvn -pl ingest-dynamic -am test`. None of them need the Internet, Docker or an API key.

**`ContentExtractorTest`**
* *Success case from the task.* `fixtures/boilerplate-page.html` is a saved page with a nav, a page header,
  a breadcrumb, a sidebar, a share bar, a footer, a cookie banner, hidden text and scripts. The cleaned text
  contains none of them, and keeps the article, its headings, the list and the table.
* Markdown with front matter, tables, code and raw HTML.
* Charset detection from `<meta>`, and NFC normalization.

**`RemoteIngestionServiceTest`** runs against a local HTTP server:
* *Failure case from the task.* In a batch of three sources, the middle one returns 404. The other two
  (a web page and a PDF) are ingested, and `failed <url>: HTTP 404` is logged.
* Full metadata, including `source_url` and `fetch_date`.
* A remote PDF goes through the static pipeline.
* `UNCHANGED` when only the markup changes, `UPDATED` when the content changes.
* Invalid entries fail on their own.
* Unsupported and empty content fails.
* GitHub docs: each file is ingested and one missing file does not stop the others. An unreachable
  repository fails as one source.

**`SafeFetcherTest`**
* `http` is refused before any request is sent.
* `file:`, `ftp:` and user-info URLs are refused.
* Redirects are followed, and each target is checked by the policy.
* Redirect loops are stopped.
* Headers are dropped when a redirect changes host.
* A slow server times out.
* A 404 becomes a `FetchException` that names the status.

**`SourceIngestControllerTest`**
* The response shape.
* `400` for an empty or oversized batch.
* `409` while a batch is running.

## Manual check (2026-12-07)

A batch was run against the real Internet with the real `SafeFetcher` (HTTPS only). It used an in-memory store
and fake embeddings, because no database or embedding key was available on the machine.

| Source | Result |
| :--- | :--- |
| ENQA ESG web page | `INGESTED`, 3 chunks. The raw HTML of 141,120 characters was cleaned to 8,794 characters of text. The cookie banner, "Privacy policy", the menu and the "skip to" link were all gone. Title `ESG` |
| `https://www.enqa.eu/this-page-does-not-exist-404/` | `FAILED`: `HTTP 404`, logged; the batch continued |
| ENQA `ESG_2015.pdf` (remote PDF) | `INGESTED`, 19 chunks, page numbers kept |
| `github.com/mkdocs/mkdocs`, folder `docs` (limited to 4 files for the check) | 4 files `INGESTED`, front matter removed |

The same cleanup applied to the Wikipedia article "Bologna Process" (327,576 characters of HTML, 39,233 of text)
also removed the cookie notice, the menu, "Log in" and the copyright footer.

Still to do with the full stack (`docker compose up`): the same batch with real embeddings and pgvector.
