package ingestcore.ingest;

import java.util.List;

/** Metadata schema of every chunk. Documented in docs/ingestion.md; retrieval filters use these names. */
public final class MetadataKeys {

    public static final String DOC_ID = "doc_id";
    public static final String VERSION = "version";
    public static final String SOURCE = "source";
    public static final String PAGE = "page";
    public static final String PAGE_END = "page_end";
    public static final String CHUNK_INDEX = "chunk_index";
    public static final String CHECKSUM = "checksum";
    public static final String TENANT_ID = "tenant_id";
    public static final String DOC_CATEGORY = "doc_category";
    public static final String TITLE = "title";
    public static final String SECTION_PATH = "section_path";
    public static final String LANGUAGE = "language";
    public static final String EMBEDDING_MODEL = "embedding_model";
    public static final String INGESTED_AT = "ingested_at";
    /**
     * {@code true} on the chunks of the current version of a document, {@code false} on the older versions that
     * are kept (S2-T2). Retrieval returns only {@code true} unless a version is asked for.
     */
    public static final String IS_LATEST = "is_latest";
    /** When this version became the current one, ISO-8601 UTC (S2-T2). */
    public static final String VALID_FROM = "valid_from";
    /** Kept older versions only (S2-T2): when a newer version took over, ISO-8601 UTC. */
    public static final String VALID_TO = "valid_to";

    /** Remote sources only (S2-T1): the URL the content came from. */
    public static final String SOURCE_URL = "source_url";
    /** Remote sources only (S2-T1): when the content was downloaded, ISO-8601 UTC. */
    public static final String FETCH_DATE = "fetch_date";

    /** Fields on every chunk. */
    public static final List<String> ALL = List.of(DOC_ID, VERSION, SOURCE, PAGE, PAGE_END, CHUNK_INDEX, CHECKSUM,
            TENANT_ID, DOC_CATEGORY, TITLE, SECTION_PATH, LANGUAGE, EMBEDDING_MODEL, INGESTED_AT, IS_LATEST,
            VALID_FROM);

    /** Fields on every chunk of a remote source: {@link #ALL} plus where and when it was fetched. */
    public static final List<String> REMOTE = List.of(DOC_ID, VERSION, SOURCE, PAGE, PAGE_END, CHUNK_INDEX,
            CHECKSUM, TENANT_ID, DOC_CATEGORY, TITLE, SECTION_PATH, LANGUAGE, EMBEDDING_MODEL, INGESTED_AT,
            IS_LATEST, VALID_FROM, SOURCE_URL, FETCH_DATE);

    private MetadataKeys() {
    }
}
