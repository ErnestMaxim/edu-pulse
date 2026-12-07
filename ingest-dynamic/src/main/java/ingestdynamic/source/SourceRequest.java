package ingestdynamic.source;

/**
 * One entry of a batch, as sent by the client. Validated per entry by {@link RemoteSource#from}, so one bad
 * entry fails on its own and the rest of the batch still runs.
 *
 * @param url      https URL of the page, PDF or Markdown file; for {@code GITHUB_DOCS}, the repository
 *                 ({@code https://github.com/<owner>/<repo>})
 * @param type     a {@link SourceType} name; {@code AUTO} when omitted
 * @param tenant   tenant id; {@code _shared} when omitted
 * @param category a {@code DocCategory} name; {@code EXTERNAL_REGULATION} when omitted
 * @param ref      {@code GITHUB_DOCS} only: branch, tag or commit; the default branch when omitted
 * @param path     {@code GITHUB_DOCS} only: folder to read; {@code docs} when omitted, {@code /} for the whole
 *                 repository
 */
public record SourceRequest(String url, String type, String tenant, String category, String ref, String path) {

    public static SourceRequest of(String url) {
        return new SourceRequest(url, null, null, null, null, null);
    }
}
