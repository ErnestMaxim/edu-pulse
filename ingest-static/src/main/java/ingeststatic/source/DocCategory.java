package ingeststatic.source;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/** The four document categories of the Higher Education blueprint. The folder name is the lower-case enum name. */
public enum DocCategory {
    EXTERNAL_REGULATION,
    ACCREDITATION_STANDARD,
    INTERNAL_POLICY,
    AUDIT_REPORT;

    public String folderName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<DocCategory> fromFolder(String folder) {
        return Arrays.stream(values()).filter(c -> c.folderName().equals(folder)).findFirst();
    }

    public static String allowedFolders() {
        return Arrays.stream(values()).map(DocCategory::folderName).collect(Collectors.joining(", "));
    }
}
