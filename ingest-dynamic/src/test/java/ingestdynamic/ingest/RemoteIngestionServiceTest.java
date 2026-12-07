package ingestdynamic.ingest;

import ingestcore.TestPdfs;
import ingestcore.chunk.BlockParser;
import ingestcore.chunk.StructureAwareChunker;
import ingestcore.ingest.InMemoryChunkStore;
import ingestcore.ingest.IngestResult;
import ingestcore.ingest.IngestResult.Status;
import ingestcore.ingest.MetadataKeys;
import ingestcore.pdf.ColumnAwarePdfReader;
import ingestcore.pdf.PdfLoader;
import ingestdynamic.Fixtures;
import ingestdynamic.TestServer;
import ingestdynamic.extract.ContentExtractor;
import ingestdynamic.fetch.HttpsOnlyPolicy;
import ingestdynamic.fetch.SafeFetcher;
import ingestdynamic.source.GitHubDocs;
import ingestdynamic.source.SourceRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.document.Document;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class RemoteIngestionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");

    private final TestServer server = new TestServer();
    private InMemoryChunkStore store;
    private RemoteIngestionService service;
    private MutableClock clock;

    /** A fixed clock that a test can move forward. */
    static final class MutableClock extends Clock {
        private Instant now = NOW;

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @BeforeEach
    void setUp() {
        store = new InMemoryChunkStore();
        clock = new MutableClock();
        // Plain http is allowed only so the local test server can be used; the https rule has its own tests.
        SafeFetcher fetcher = new SafeFetcher(new HttpsOnlyPolicy(false), Duration.ofSeconds(5), 3, "test", clock);
        GitHubDocs github = new GitHubDocs(fetcher, server.url("/api"), server.url("/raw"), "github.com", "", 10);
        service = new RemoteIngestionService(fetcher, github, new ContentExtractor(), new PdfLoader(20),
                new ColumnAwarePdfReader(), new BlockParser(), new StructureAwareChunker(200, 30, 20), store,
                "test-embedding-model", clock);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private String url(String path) {
        return server.url(path).toString();
    }

    private List<Document> chunksOf(String url) {
        return store.chunks.values().stream()
                .filter(d -> url.equals(d.getMetadata().get(MetadataKeys.SOURCE_URL))).toList();
    }

    @Test
    void failedSourceInTheMiddleIsLoggedAndTheOtherTwoAreIngested(CapturedOutput output) {
        server.serve("/exams.html", "text/html; charset=utf-8", Fixtures.text("boilerplate-page.html"))
                .serve("/regulation.pdf", "application/pdf", TestPdfs.regulation(2));

        IngestResult.Report report = service.ingestBatch(List.of(
                SourceRequest.of(url("/exams.html")),
                SourceRequest.of(url("/gone.html")),
                SourceRequest.of(url("/regulation.pdf"))));

        assertThat(report.files()).extracting(IngestResult::path, IngestResult::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple(url("/exams.html"), Status.INGESTED),
                org.assertj.core.groups.Tuple.tuple(url("/gone.html"), Status.FAILED),
                org.assertj.core.groups.Tuple.tuple(url("/regulation.pdf"), Status.INGESTED));
        assertThat(report.ingested()).isEqualTo(2);
        assertThat(report.failed()).isEqualTo(1);
        assertThat(report.files().get(1).message()).isEqualTo("HTTP 404");
        assertThat(output).contains("failed " + url("/gone.html") + ": HTTP 404");
        assertThat(chunksOf(url("/exams.html"))).isNotEmpty();
        assertThat(chunksOf(url("/regulation.pdf"))).isNotEmpty();
        assertThat(chunksOf(url("/gone.html"))).isEmpty();
    }

    @Test
    void everyChunkCarriesTheSchemaPlusSourceUrlAndFetchDate() {
        server.serve("/exams.html", "text/html", Fixtures.text("boilerplate-page.html"));

        service.ingestBatch(List.of(new SourceRequest(url("/exams.html"), "WEB_PAGE", "upt", "internal_policy",
                null, null)));

        List<Document> chunks = chunksOf(url("/exams.html"));
        assertThat(chunks).isNotEmpty().allSatisfy(d -> {
            Map<String, Object> m = d.getMetadata();
            assertThat(m).containsKeys(MetadataKeys.REMOTE.toArray(String[]::new));
            assertThat(m.get(MetadataKeys.SOURCE_URL)).isEqualTo(url("/exams.html"));
            assertThat(m.get(MetadataKeys.FETCH_DATE)).isEqualTo("2026-12-07T10:00:00Z");
            assertThat(m.get(MetadataKeys.DOC_ID)).isEqualTo(url("/exams.html").toLowerCase());
            assertThat(m.get(MetadataKeys.SOURCE)).isEqualTo("exams.html");
            assertThat(m.get(MetadataKeys.TITLE)).isEqualTo("Regulation on Examinations");
            assertThat(m.get(MetadataKeys.TENANT_ID)).isEqualTo("upt");
            assertThat(m.get(MetadataKeys.DOC_CATEGORY)).isEqualTo("INTERNAL_POLICY");
            assertThat(m.get(MetadataKeys.VERSION)).isEqualTo(1);
            assertThat(m.get(MetadataKeys.PAGE)).isEqualTo(1);
            assertThat(d.getText()).doesNotContain("COOKIE BANNER", "FOOTER", "NAV LINK");
        });
        assertThat(store.manifest).containsKey(url("/exams.html").toLowerCase());
    }

    @Test
    void remotePdfGoesThroughTheStaticPipeline() {
        byte[] pdf = TestPdfs.regulation(2);
        server.serve("/files/regulament.pdf", "application/octet-stream", pdf);

        IngestResult result = service.ingestBatch(List.of(SourceRequest.of(url("/files/regulament.pdf")))).files()
                .getFirst();

        assertThat(result.status()).isEqualTo(Status.INGESTED);
        List<Document> chunks = chunksOf(url("/files/regulament.pdf"));
        assertThat(chunks).extracting(d -> d.getMetadata().get(MetadataKeys.TITLE))
                .containsOnly("Regulation on Examinations");
        assertThat(chunks).extracting(d -> d.getMetadata().get(MetadataKeys.PAGE_END)).contains(2);
        assertThat(chunks.getFirst().getMetadata().get(MetadataKeys.CHECKSUM))
                .isEqualTo(PdfLoader.sha256(pdf));
    }

    private static final String V1 = "<main><h1>Rules</h1><p>Version one of the rules.</p></main>";
    private static final String V2 = "<main><h1>Rules</h1><p>Version two of the rules.</p></main>";

    private IngestResult ingestPage(String html) {
        server.serve("/page.html", "text/html", html);
        return service.ingestBatch(List.of(SourceRequest.of(url("/page.html")))).files().getFirst();
    }

    private String pageId() {
        return url("/page.html").toLowerCase();
    }

    @Test
    void sameContentDoesNotCreateANewVersion() {
        ingestPage(V1);
        int count = store.chunks.size();

        // Different markup, same content: not re-embedded, no version 2.
        IngestResult second = ingestPage(V1 + "<footer>Rendered at 10:01</footer>");

        assertThat(second.status()).isEqualTo(Status.UNCHANGED);
        assertThat(store.chunks).hasSize(count);
        assertThat(store.embedCalls).isEqualTo(1);
        assertThat(store.addVersionCalls).isEqualTo(1);
        assertThat(store.versionOf(pageId(), 2)).isEmpty();
        assertThat(store.latestOf(pageId())).allSatisfy(d ->
                assertThat(d.getMetadata().get(MetadataKeys.IS_LATEST)).isEqualTo(true));
    }

    @Test
    void changedContentAddsAVersionAndKeepsTheOldOneAsNotLatest() {
        ingestPage(V1);
        int v1Count = store.chunks.size();
        clock.advance(Duration.ofHours(1));

        IngestResult second = ingestPage(V2);

        assertThat(second.status()).isEqualTo(Status.UPDATED);
        assertThat(second.previousChunks()).isEqualTo(v1Count);
        assertThat(second.message()).isEqualTo("Added version 2; version 1 kept as not latest");
        assertThat(store.replaceCalls).isZero();
        assertThat(store.versionOf(pageId(), 1)).hasSize(v1Count).allSatisfy(d -> {
            assertThat(d.getText()).contains("Version one");
            assertThat(d.getMetadata().get(MetadataKeys.IS_LATEST)).isEqualTo(false);
            assertThat(d.getMetadata().get(MetadataKeys.VALID_FROM)).isEqualTo("2026-12-07T10:00:00Z");
            assertThat(d.getMetadata().get(MetadataKeys.VALID_TO)).isEqualTo("2026-12-07T11:00:00Z");
        });
        assertThat(store.latestOf(pageId())).isNotEmpty().allSatisfy(d -> {
            assertThat(d.getText()).contains("Version two");
            assertThat(d.getMetadata().get(MetadataKeys.VERSION)).isEqualTo(2);
            assertThat(d.getMetadata().get(MetadataKeys.IS_LATEST)).isEqualTo(true);
            assertThat(d.getMetadata().get(MetadataKeys.VALID_FROM)).isEqualTo("2026-12-07T11:00:00Z");
            assertThat(d.getMetadata()).doesNotContainKey(MetadataKeys.VALID_TO);
        });
        assertThat(store.manifest.get(pageId()).version()).isEqualTo(2);
    }

    @Test
    void contentThatChangesBackBecomesANewVersionWithItsOwnIds() {
        ingestPage(V1);
        ingestPage(V2);

        IngestResult third = ingestPage(V1);

        assertThat(third.status()).isEqualTo(Status.UPDATED);
        assertThat(store.versionOf(pageId(), 3)).isNotEmpty().allSatisfy(d ->
                assertThat(d.getText()).contains("Version one"));
        assertThat(store.versionOf(pageId(), 1)).isNotEmpty();
        assertThat(store.latestOf(pageId())).extracting(d -> d.getMetadata().get(MetadataKeys.VERSION))
                .containsOnly(3);
    }

    @Test
    void failedWriteOfANewVersionLeavesTheOldOneLatest(CapturedOutput output) {
        ingestPage(V1);
        var before = Map.copyOf(store.chunks);
        store.failOnReplace = new IllegalStateException("insert failed");

        IngestResult result = ingestPage(V2);

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.message()).contains("previous version 1 kept");
        assertThat(store.chunks).isEqualTo(before);
        assertThat(store.latestOf(pageId())).isNotEmpty().allSatisfy(d -> {
            assertThat(d.getMetadata().get(MetadataKeys.IS_LATEST)).isEqualTo(true);
            assertThat(d.getText()).contains("Version one");
        });
        assertThat(output).contains("failed " + url("/page.html"));
    }

    @Test
    void failedDownloadOfAStoredSourceKeepsAndReportsThePreviousVersion(CapturedOutput output) {
        server.serve("/page.html", "text/html", "<main><h1>Rules</h1><p>Stored rules text.</p></main>");
        service.ingestBatch(List.of(SourceRequest.of(url("/page.html"))));
        int stored = chunksOf(url("/page.html")).size();

        // The download fails before the stored version is looked up (as a timeout does).
        server.status("/page.html", 503);
        IngestResult result = service.ingestBatch(List.of(SourceRequest.of(url("/page.html")))).files().getFirst();

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.chunks()).isEqualTo(stored);
        assertThat(result.message()).isEqualTo("HTTP 503; previous version 1 kept (" + stored + " chunks)");
        assertThat(chunksOf(url("/page.html"))).hasSize(stored);
        assertThat(output).contains("failed " + url("/page.html") + ": HTTP 503; previous version 1 kept");
    }

    @Test
    void invalidEntriesFailOnTheirOwn(CapturedOutput output) {
        server.serve("/ok.html", "text/html", "<p>Fine content here.</p>");

        IngestResult.Report report = service.ingestBatch(List.of(
                new SourceRequest("not a url", null, null, null, null, null),
                new SourceRequest(url("/ok.html"), null, "Bad Tenant!", null, null, null),
                new SourceRequest(url("/ok.html"), null, null, "recipes", null, null),
                new SourceRequest(url("/ok.html"), "VIDEO", null, null, null, null),
                SourceRequest.of(url("/ok.html"))));

        assertThat(report.files()).extracting(IngestResult::status)
                .containsExactly(Status.FAILED, Status.FAILED, Status.FAILED, Status.FAILED, Status.INGESTED);
        assertThat(output).contains("failed not a url:", "Invalid tenant", "Unknown category 'recipes'",
                "Unknown source type 'VIDEO'");
    }

    @Test
    void unsupportedContentTypeAndEmptyPagesFail() {
        server.serve("/data.json", "application/json", "{\"a\":1}")
                .serve("/empty.html", "text/html", "<nav>Menu only</nav><footer>Footer</footer>")
                .serve("/fake.pdf", "text/html", "<p>Please log in</p>");

        List<IngestResult> results = service.ingestBatch(List.of(
                SourceRequest.of(url("/data.json")),
                SourceRequest.of(url("/empty.html")),
                new SourceRequest(url("/fake.pdf"), "PDF", null, null, null, null))).files();

        assertThat(results).extracting(IngestResult::message).containsExactly(
                "Unsupported content type 'application/json': expected an HTML page, a PDF or a Markdown file",
                "No readable text left after removing boilerplate",
                "Not a PDF file: the %PDF- header is missing");
        assertThat(store.chunks).isEmpty();
    }

    @Test
    void githubDocsIngestsEachMarkdownFileAndOneMissingFileDoesNotStopTheRest(CapturedOutput output) {
        server.serve("/api/repos/acme/handbook", "application/json", "{\"default_branch\":\"main\"}")
                .serve("/api/repos/acme/handbook/git/trees/main?recursive=1", "application/json", """
                        {"truncated": false, "tree": [
                          {"path": "README.md", "type": "blob"},
                          {"path": "docs", "type": "tree"},
                          {"path": "docs/intro.md", "type": "blob"},
                          {"path": "docs/guide/setup.markdown", "type": "blob"},
                          {"path": "docs/guide/missing.md", "type": "blob"},
                          {"path": "docs/logo.png", "type": "blob"}
                        ]}""")
                .serve("/raw/acme/handbook/main/docs/intro.md", "text/plain", "# Introduction\n\nWelcome to the handbook.")
                .serve("/raw/acme/handbook/main/docs/guide/setup.markdown", "text/plain",
                        "---\ntitle: Setup guide\n---\n\n## Steps\n\nInstall the tools first.");

        IngestResult.Report report = service.ingestBatch(List.of(new SourceRequest(
                "https://github.com/acme/handbook", "GITHUB_DOCS", null, "accreditation_standard", null, null)));

        assertThat(report.files()).extracting(IngestResult::path, IngestResult::status).containsExactly(
                org.assertj.core.groups.Tuple.tuple("https://github.com/acme/handbook/blob/main/docs/guide/missing.md",
                        Status.FAILED),
                org.assertj.core.groups.Tuple.tuple("https://github.com/acme/handbook/blob/main/docs/guide/setup.markdown",
                        Status.INGESTED),
                org.assertj.core.groups.Tuple.tuple("https://github.com/acme/handbook/blob/main/docs/intro.md",
                        Status.INGESTED));
        assertThat(output).contains("failed https://github.com/acme/handbook/blob/main/docs/guide/missing.md: HTTP 404");
        List<Document> setup = chunksOf("https://github.com/acme/handbook/blob/main/docs/guide/setup.markdown");
        assertThat(setup).singleElement().satisfies(d -> {
            assertThat(d.getMetadata().get(MetadataKeys.TITLE)).isEqualTo("Setup guide");
            assertThat(d.getMetadata().get(MetadataKeys.SOURCE)).isEqualTo("setup.markdown");
            assertThat(d.getMetadata().get(MetadataKeys.DOC_CATEGORY)).isEqualTo("ACCREDITATION_STANDARD");
            assertThat(d.getText()).contains("Install the tools first.").doesNotContain("title:");
        });
        assertThat(server.received()).extracting(TestServer.Received::path).doesNotContain("/raw/acme/handbook/main/README.md");
    }

    @Test
    void githubDocsWithAnUnreachableApiFailsAsOneSource(CapturedOutput output) {
        server.serve("/page.html", "text/html", "<p>Still ingested after the repository failed.</p>");

        IngestResult.Report report = service.ingestBatch(List.of(
                new SourceRequest("https://github.com/acme/nothing", "GITHUB_DOCS", null, null, "main", "docs"),
                SourceRequest.of(url("/page.html"))));

        assertThat(report.files()).extracting(IngestResult::status).containsExactly(Status.FAILED, Status.INGESTED);
        assertThat(output).contains("failed https://github.com/acme/nothing: HTTP 404");
    }

    @Test
    void githubDocsNeedsARepositoryUrl() {
        IngestResult result = service.ingestBatch(List.of(new SourceRequest(
                "https://example.org/acme/handbook", "GITHUB_DOCS", null, null, null, null))).files().getFirst();

        assertThat(result.status()).isEqualTo(Status.FAILED);
        assertThat(result.message()).startsWith("GITHUB_DOCS needs a repository URL https://github.com/");
    }

    @Test
    void docIdIsTheCanonicalUrl() {
        assertThat(ingestdynamic.source.RemoteDocId.of(URI.create("HTTPS://Docs.Example.org:443/Guide/Intro/#top")))
                .isEqualTo("https://docs.example.org/guide/intro");
        assertThat(ingestdynamic.source.RemoteDocId.of(URI.create("https://example.org/page?id=5")))
                .isEqualTo("https://example.org/page?id=5");
        assertThat(ingestdynamic.source.RemoteDocId.sourceName(URI.create("https://example.org/a/Regulament%20Examene.pdf")))
                .isEqualTo("Regulament Examene.pdf");
        assertThat(ingestdynamic.source.RemoteDocId.sourceName(URI.create("https://example.org/")))
                .isEqualTo("example.org");
    }
}
