package ingeststatic.ingest;

import java.util.List;

/**
 * Outcome of ingesting one file.
 *
 * @param chunks         chunks stored for the document after this run
 * @param previousChunks chunks of the version that was replaced ({@code UPDATED}), otherwise 0
 */
public record IngestResult(String path, Status status, String docId, int chunks, int previousChunks,
                           String message) {

    public enum Status {
        /** New document, chunks stored. */
        INGESTED,
        /** Same checksum as the stored chunks: nothing written. */
        UNCHANGED,
        /** Content changed: the old chunks were replaced by the new ones in one transaction. */
        UPDATED,
        /** Rejected or failed: nothing written, a previously stored version is kept. */
        FAILED
    }

    /** Outcome of a folder scan. */
    public record Report(int ingested, int unchanged, int updated, int failed, List<IngestResult> files) {
        public static Report of(List<IngestResult> files) {
            return new Report(count(files, Status.INGESTED), count(files, Status.UNCHANGED),
                    count(files, Status.UPDATED), count(files, Status.FAILED), List.copyOf(files));
        }

        private static int count(List<IngestResult> files, Status status) {
            return (int) files.stream().filter(f -> f.status() == status).count();
        }
    }
}
