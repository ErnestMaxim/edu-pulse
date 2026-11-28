package ingeststatic.ingest;

import java.util.List;

/** Outcome of ingesting one file. */
public record IngestResult(String path, Status status, String docId, int chunks, String message) {

    public enum Status {
        /** New document, chunks stored. */
        INGESTED,
        /** Same checksum as the stored chunks: nothing written. */
        UNCHANGED,
        /** Content differs from the stored version. Replacement is S1-T2; nothing written for now. */
        CHANGED,
        /** Rejected or failed: nothing written. */
        FAILED
    }

    /** Outcome of a folder scan. */
    public record Report(int ingested, int unchanged, int changed, int failed, List<IngestResult> files) {
        public static Report of(List<IngestResult> files) {
            return new Report(count(files, Status.INGESTED), count(files, Status.UNCHANGED),
                    count(files, Status.CHANGED), count(files, Status.FAILED), List.copyOf(files));
        }

        private static int count(List<IngestResult> files, Status status) {
            return (int) files.stream().filter(f -> f.status() == status).count();
        }
    }
}
