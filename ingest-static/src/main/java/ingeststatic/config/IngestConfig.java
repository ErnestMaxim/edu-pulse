package ingeststatic.config;

import ingeststatic.chunk.BlockParser;
import ingeststatic.chunk.StructureAwareChunker;
import ingeststatic.ingest.IngestionService;
import ingeststatic.pdf.ColumnAwarePdfReader;
import ingeststatic.pdf.PdfLoader;
import ingeststatic.store.ChunkStore;
import ingeststatic.store.PgChunkStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class IngestConfig {

    private static final Logger log = LoggerFactory.getLogger(IngestConfig.class);

    /**
     * The {@code VectorStore} parameter is not used by the store: it makes Spring create {@code PgVectorStore}
     * first, which creates the {@code vector_store} table and its HNSW index.
     */
    @Bean
    ChunkStore chunkStore(VectorStore vectorStore, EmbeddingModel embeddingModel, JdbcTemplate jdbc,
                          TransactionTemplate tx, IngestProperties props,
                          @Value("${spring.ai.vectorstore.pgvector.schema-name:public}") String schema,
                          @Value("${spring.ai.vectorstore.pgvector.table-name:vector_store}") String table) {
        return new PgChunkStore(embeddingModel, jdbc, tx, schema, table, props.manifest().enabled());
    }

    @Bean
    IngestionService ingestionService(IngestProperties props, ChunkStore store,
                                      @Value("${spring.ai.openai.embedding.options.model:unknown}") String model) {
        var chunk = props.chunk();
        log.info("Chunking: size={} tokens, overlap={} tokens, min={} tokens; embedding model {}",
                chunk.size(), chunk.overlap(), chunk.minTokens(), model);
        return new IngestionService(Path.of(props.resources().path()), new PdfLoader(props.ingest().maxFileMb()),
                new ColumnAwarePdfReader(), new BlockParser(),
                new StructureAwareChunker(chunk.size(), chunk.overlap(), chunk.minTokens()), store, model,
                Clock.systemUTC());
    }

    @Bean
    ApplicationRunner ingestOnStartup(IngestProperties props, IngestionService service) {
        return args -> {
            if (props.ingest().onStartup()) {
                service.ingestAll();
            }
        };
    }
}
