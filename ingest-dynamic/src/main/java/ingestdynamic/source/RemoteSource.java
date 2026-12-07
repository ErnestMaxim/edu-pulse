package ingestdynamic.source;

import ingestcore.source.DocCategory;
import ingestcore.source.InvalidDocumentException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A validated batch entry.
 *
 * @param ref  {@code GITHUB_DOCS} only, may be {@code null} (default branch)
 * @param path {@code GITHUB_DOCS} only: folder inside the repository, without leading or trailing slash;
 *             empty for the whole repository
 */
public record RemoteSource(URI url, SourceType type, String tenantId, DocCategory category, String ref,
                           String path) {

    public static final String SHARED_TENANT = "_shared";
    public static final DocCategory DEFAULT_CATEGORY = DocCategory.EXTERNAL_REGULATION;
    public static final String DEFAULT_DOCS_PATH = "docs";

    // Same rule as the tenant folders of ingest-static (SourcePath).
    private static final Pattern TENANT = Pattern.compile("_shared|[a-z0-9][a-z0-9_-]{0,62}");
    private static final Pattern REF = Pattern.compile("[A-Za-z0-9._/-]{1,200}");
    private static final Pattern REPO_PATH = Pattern.compile("[A-Za-z0-9._/ -]{0,300}");

    /**
     * Validates a batch entry. The URL scheme is not checked here: that is the fetcher's policy.
     *
     * @throws InvalidDocumentException if a field is missing or invalid
     */
    public static RemoteSource from(SourceRequest r) {
        if (r == null || r.url() == null || r.url().isBlank()) {
            throw new InvalidDocumentException("Source has no url");
        }
        URI url;
        try {
            url = new URI(r.url().trim());
        } catch (URISyntaxException e) {
            throw new InvalidDocumentException("Invalid url '" + r.url() + "': " + e.getReason());
        }
        if (!url.isAbsolute() || url.getHost() == null) {
            throw new InvalidDocumentException("Url must be absolute with a host: '" + r.url() + "'");
        }
        SourceType type = parseType(r.type());
        String tenant = blank(r.tenant()) ? SHARED_TENANT : r.tenant().trim();
        if (!TENANT.matcher(tenant).matches()) {
            throw new InvalidDocumentException("Invalid tenant '" + tenant
                    + "': use lower-case letters, digits, '-' or '_', or _shared");
        }
        DocCategory category = blank(r.category()) ? DEFAULT_CATEGORY
                : DocCategory.fromFolder(r.category().trim().toLowerCase(Locale.ROOT))
                        .orElseThrow(() -> new InvalidDocumentException("Unknown category '" + r.category()
                                + "'. Allowed: " + DocCategory.allowedFolders()));
        String ref = null;
        String path = "";
        if (type == SourceType.GITHUB_DOCS) {
            if (!blank(r.ref())) {
                ref = r.ref().trim();
                if (!REF.matcher(ref).matches() || ref.contains("..")) {
                    throw new InvalidDocumentException("Invalid git ref '" + r.ref() + "'");
                }
            }
            path = r.path() == null ? DEFAULT_DOCS_PATH : r.path().trim().replaceAll("^/+|/+$", "");
            if (!REPO_PATH.matcher(path).matches() || path.contains("..")) {
                throw new InvalidDocumentException("Invalid repository path '" + r.path() + "'");
            }
        } else if (!blank(r.ref()) || !blank(r.path())) {
            throw new InvalidDocumentException("ref and path are only used with type GITHUB_DOCS");
        }
        return new RemoteSource(url, type, tenant, category, ref, path);
    }

    private static SourceType parseType(String type) {
        if (blank(type)) {
            return SourceType.AUTO;
        }
        try {
            return SourceType.valueOf(type.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new InvalidDocumentException("Unknown source type '" + type + "'. Allowed: AUTO, WEB_PAGE, PDF,"
                    + " MARKDOWN, GITHUB_DOCS");
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
