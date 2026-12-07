package ingestdynamic.source;

import ingestcore.source.InvalidDocumentException;
import ingestdynamic.fetch.FetchedResource;
import ingestdynamic.fetch.SafeFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lists the Markdown files of a GitHub repository folder through the GitHub REST API (one tree request) and
 * gives the raw URL to download each one. All requests go through {@link SafeFetcher}.
 *
 * <p>Without a token the API allows 60 requests per hour per IP; listing a repository costs one or two.
 * A token ({@code GITHUB_TOKEN}) raises the limit and is only sent to the GitHub hosts.
 */
public class GitHubDocs {

    private static final Logger log = LoggerFactory.getLogger(GitHubDocs.class);
    private static final Pattern REPO_URL =
            Pattern.compile("/([A-Za-z0-9_.-]{1,100})/([A-Za-z0-9_.-]{1,100}?)(?:\\.git)?/?");

    /** A Markdown file of the repository. */
    public record RepoFile(String path, URI rawUrl, URI htmlUrl) {
    }

    private final SafeFetcher fetcher;
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI apiBase;
    private final URI rawBase;
    private final String webHost;
    private final String token;
    private final int maxFiles;

    /**
     * @param apiBase  {@code https://api.github.com}
     * @param rawBase  {@code https://raw.githubusercontent.com}
     * @param webHost  {@code github.com}: the host repository URLs must use
     * @param token    API token, or empty
     * @param maxFiles at most this many files are ingested per repository
     */
    public GitHubDocs(SafeFetcher fetcher, URI apiBase, URI rawBase, String webHost, String token, int maxFiles) {
        this.fetcher = fetcher;
        this.apiBase = stripSlash(apiBase);
        this.rawBase = stripSlash(rawBase);
        this.webHost = webHost.toLowerCase(Locale.ROOT);
        this.token = token == null ? "" : token.trim();
        this.maxFiles = maxFiles;
    }

    /** Headers for GitHub requests; {@link SafeFetcher} drops them if a redirect leaves the host. */
    public Map<String, String> headers() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/vnd.github+json");
        h.put("X-GitHub-Api-Version", "2022-11-28");
        if (!token.isEmpty()) {
            h.put("Authorization", "Bearer " + token);
        }
        return h;
    }

    /**
     * Lists the {@code .md} and {@code .markdown} files under {@code source.path()}, sorted by path.
     *
     * @throws InvalidDocumentException if the URL is not a repository or the folder has no Markdown files
     * @throws ingestdynamic.fetch.FetchException if GitHub cannot be reached or answers with an error
     */
    public List<RepoFile> list(RemoteSource source) {
        String host = source.url().getHost().toLowerCase(Locale.ROOT);
        Matcher m = REPO_URL.matcher(source.url().getPath() == null ? "" : source.url().getPath());
        if (!host.equals(webHost) || !m.matches()) {
            throw new InvalidDocumentException("GITHUB_DOCS needs a repository URL https://" + webHost
                    + "/<owner>/<repo>; choose the branch and folder with the ref and path fields");
        }
        String owner = m.group(1);
        String repo = m.group(2);
        String ref = source.ref() != null ? source.ref() : defaultBranch(owner, repo);

        JsonNode tree = get(apiBase + "/repos/" + owner + "/" + repo + "/git/trees/" + encodePath(ref)
                + "?recursive=1");
        if (tree.path("truncated").asBoolean(false)) {
            log.warn("GitHub tree of {}/{}@{} is truncated; some files may be missing", owner, repo, ref);
        }
        String prefix = source.path().isEmpty() ? "" : source.path() + "/";
        List<String> paths = new ArrayList<>();
        for (JsonNode entry : tree.path("tree")) {
            String path = entry.path("path").asString("");
            String lower = path.toLowerCase(Locale.ROOT);
            if ("blob".equals(entry.path("type").asString("")) && path.startsWith(prefix)
                    && (lower.endsWith(".md") || lower.endsWith(".markdown"))) {
                paths.add(path);
            }
        }
        if (paths.isEmpty()) {
            throw new InvalidDocumentException("No Markdown files under '" + (prefix.isEmpty() ? "/" : prefix)
                    + "' in " + owner + "/" + repo + "@" + ref);
        }
        paths.sort(null);
        if (paths.size() > maxFiles) {
            log.warn("{}/{} has {} Markdown files under '{}'; only the first {} are ingested", owner, repo,
                    paths.size(), prefix, maxFiles);
            paths = paths.subList(0, maxFiles);
        }
        List<RepoFile> files = new ArrayList<>(paths.size());
        for (String path : paths) {
            String encoded = encodePath(path);
            files.add(new RepoFile(path,
                    URI.create(rawBase + "/" + owner + "/" + repo + "/" + encodePath(ref) + "/" + encoded),
                    URI.create("https://" + webHost + "/" + owner + "/" + repo + "/blob/" + encodePath(ref) + "/"
                            + encoded)));
        }
        return files;
    }

    private String defaultBranch(String owner, String repo) {
        String branch = get(apiBase + "/repos/" + owner + "/" + repo).path("default_branch").asString("");
        if (branch.isEmpty()) {
            throw new InvalidDocumentException("GitHub did not report a default branch for " + owner + "/" + repo);
        }
        return branch;
    }

    private JsonNode get(String url) {
        FetchedResource r = fetcher.fetch(URI.create(url), headers());
        try {
            return json.readTree(r.body());
        } catch (RuntimeException e) {
            throw new InvalidDocumentException("GitHub returned invalid JSON for " + url);
        }
    }

    /** Percent-encodes each segment of a slash-separated path. */
    static String encodePath(String path) {
        List<String> parts = new ArrayList<>();
        for (String segment : path.split("/", -1)) {
            parts.add(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return String.join("/", parts);
    }

    private static URI stripSlash(URI uri) {
        String s = uri.toString();
        return URI.create(s.endsWith("/") ? s.substring(0, s.length() - 1) : s);
    }
}
