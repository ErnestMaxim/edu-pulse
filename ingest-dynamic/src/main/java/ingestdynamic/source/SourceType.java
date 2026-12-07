package ingestdynamic.source;

/** What a remote source is, which decides how it is parsed. */
public enum SourceType {
    /** Decided from the response: the {@code Content-Type}, the {@code %PDF-} header or a {@code .md} path. */
    AUTO,
    /** An HTML page: boilerplate is removed and the main content kept. */
    WEB_PAGE,
    /** A PDF: parsed by the same pipeline as ingest-static. */
    PDF,
    /** One Markdown file. */
    MARKDOWN,
    /** The Markdown files of a GitHub repository folder, one document per file. */
    GITHUB_DOCS
}
