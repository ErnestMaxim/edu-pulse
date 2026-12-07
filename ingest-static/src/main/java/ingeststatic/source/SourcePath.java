package ingeststatic.source;

import ingestcore.source.DocCategory;
import ingestcore.source.InvalidDocumentException;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Where a file sits in the resource folder: {@code <tenant>/<category>/[sub/folders/]<file>.pdf}.
 *
 * @param docId    normalized relative path; stable when the file content changes
 * @param tenantId tenant folder, or {@code _shared} for documents that apply to every tenant
 * @param category document category from the second folder
 * @param fileName file name as it appears in the folder (used as {@code source})
 */
public record SourcePath(String docId, String tenantId, DocCategory category, String fileName) {

    public static final String SHARED_TENANT = "_shared";

    private static final Pattern TENANT = Pattern.compile("_shared|[a-z0-9][a-z0-9_-]{0,62}");

    /** Builds the source path of {@code file} relative to {@code root}. */
    public static SourcePath of(Path root, Path file) {
        Path absRoot = root.toAbsolutePath().normalize();
        Path absFile = file.toAbsolutePath().normalize();
        if (!absFile.startsWith(absRoot)) {
            throw new InvalidDocumentException("File is outside the resource folder: " + file);
        }
        return parse(absRoot.relativize(absFile).toString().replace('\\', '/'));
    }

    /** Parses a relative path such as {@code upt\Internal_Policy\Regulament.pdf}. */
    public static SourcePath parse(String relativePath) {
        String normalized = normalize(relativePath);
        String[] parts = normalized.split("/");
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new InvalidDocumentException("Invalid path segment in '" + relativePath + "'");
            }
        }
        if (parts.length < 3) {
            throw new InvalidDocumentException("'" + relativePath
                    + "' must be placed at <tenant>/<category>/<file>.pdf, for example upt/internal_policy/regulament.pdf");
        }
        String tenant = parts[0];
        if (!TENANT.matcher(tenant).matches()) {
            throw new InvalidDocumentException("Invalid tenant folder '" + tenant
                    + "': use lower-case letters, digits, '-' or '_', or _shared");
        }
        DocCategory category = DocCategory.fromFolder(parts[1]).orElseThrow(() -> new InvalidDocumentException(
                "Unknown category folder '" + parts[1] + "' in '" + relativePath + "'. Allowed: "
                        + DocCategory.allowedFolders()));
        String originalName = Path.of(relativePath.replace('\\', '/')).getFileName().toString();
        if (!normalized.endsWith(".pdf")) {
            int dot = originalName.lastIndexOf('.');
            String ext = dot < 0 ? "(none)" : originalName.substring(dot);
            throw new InvalidDocumentException("Unsupported file type " + ext + " for '" + relativePath
                    + "': only PDF files are ingested");
        }
        return new SourcePath(normalized, tenant, category, originalName);
    }

    /** Forward slashes, no leading "./", Unicode NFC, lower case. */
    static String normalize(String path) {
        String p = Normalizer.normalize(path.trim(), Normalizer.Form.NFC).replace('\\', '/');
        while (p.startsWith("./")) {
            p = p.substring(2);
        }
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        p = p.replaceAll("/{2,}", "/");
        return p.toLowerCase(Locale.ROOT);
    }
}
