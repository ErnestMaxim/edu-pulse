package ingestdynamic.config;

import ingestcore.chunk.BlockParser;
import ingestcore.chunk.StructureAwareChunker;
import ingestcore.pdf.ColumnAwarePdfReader;
import ingestcore.pdf.PdfLoader;
import ingestcore.store.ChunkStore;
import ingestcore.store.PgChunkStore;
import ingestdynamic.extract.ContentExtractor;
import ingestdynamic.fetch.HttpsOnlyPolicy;
import ingestdynamic.fetch.SafeFetcher;
import ingestdynamic.ingest.RemoteIngestionService;
import ingestdynamic.source.GitHubDocs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class DynamicIngestConfig {

    private static final Logger log = LoggerFactory.getLogger(DynamicIngestConfig.class);

    @Bean
    SafeFetcher safeFetcher(DynamicIngestProperties props) {
        var ingest = props.ingest();
        if (!ingest.httpsOnly()) {
            log.warn("app.ingest.https-only is false: plain http URLs will be fetched");
        }
        return new SafeFetcher(new HttpsOnlyPolicy(ingest.httpsOnly()), Duration.ofSeconds(ingest.timeoutSeconds()),
                ingest.maxRedirects(), ingest.userAgent(), Clock.systemUTC());
    }

    @Bean
    GitHubDocs gitHubDocs(SafeFetcher fetcher, DynamicIngestProperties props) {
        var gh = props.github();
        return new GitHubDocs(fetcher, URI.create(gh.apiUrl()), URI.create(gh.rawUrl()), gh.webHost(), gh.token(),
                gh.maxFiles());
    }

    /** Same table as ingest-static, which creates it; this service only adds and replaces its own documents. */
    @Bean
    ChunkStore chunkStore(EmbeddingModel embeddingModel, JdbcTemplate jdbc, TransactionTemplate tx,
                          @Value("${spring.ai.vectorstore.pgvector.schema-name:public}") String schema,
                          @Value("${spring.ai.vectorstore.pgvector.table-name:vector_store}") String table) {
        return new PgChunkStore(embeddingModel, jdbc, tx, schema, table, true);
    }

    @Bean
    RemoteIngestionService remoteIngestionService(SafeFetcher fetcher, GitHubDocs github, ChunkStore store,
                                                  DynamicIngestProperties props,
                                                  @Value("${spring.ai.openai.embedding.options.model:unknown}")
                                                  String model) {
        var chunk = props.chunk();
        log.info("Remote ingestion: timeout {} s, https only {}, chunk size={} overlap={} min={}; embedding model {}",
                props.ingest().timeoutSeconds(), props.ingest().httpsOnly(), chunk.size(), chunk.overlap(),
                chunk.minTokens(), model);
        return new RemoteIngestionService(fetcher, github, new ContentExtractor(),
                new PdfLoader(props.ingest().maxSizeMb()), new ColumnAwarePdfReader(), new BlockParser(),
                new StructureAwareChunker(chunk.size(), chunk.overlap(), chunk.minTokens()), store, model,
                Clock.systemUTC());
    }
}
