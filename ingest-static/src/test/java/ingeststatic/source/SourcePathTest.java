package ingeststatic.source;

import ingestcore.source.DocCategory;
import ingestcore.source.InvalidDocumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SourcePathTest {

    @Test
    void parsesTenantCategoryAndStableDocId() {
        SourcePath p = SourcePath.parse("upt/internal_policy/Regulament-Examene.pdf");
        assertThat(p.docId()).isEqualTo("upt/internal_policy/regulament-examene.pdf");
        assertThat(p.tenantId()).isEqualTo("upt");
        assertThat(p.category()).isEqualTo(DocCategory.INTERNAL_POLICY);
        assertThat(p.fileName()).isEqualTo("Regulament-Examene.pdf");
    }

    @Test
    void normalizesWindowsSeparatorsCaseAndLeadingDot() {
        assertThat(SourcePath.parse(".\\UPT\\Internal_Policy\\sub\\\\X.PDF").docId())
                .isEqualTo("upt/internal_policy/sub/x.pdf");
    }

    @Test
    void sharedTenantIsAllowed() {
        SourcePath p = SourcePath.parse("_shared/external_regulation/gdpr.pdf");
        assertThat(p.tenantId()).isEqualTo(SourcePath.SHARED_TENANT);
        assertThat(p.category()).isEqualTo(DocCategory.EXTERNAL_REGULATION);
    }

    @Test
    void relativizesAgainstRoot() {
        Path root = Path.of("res");
        assertThat(SourcePath.of(root, root.resolve("upt/audit_report/r.pdf")).docId())
                .isEqualTo("upt/audit_report/r.pdf");
        assertThatThrownBy(() -> SourcePath.of(root, Path.of("elsewhere/upt/audit_report/r.pdf")))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("outside");
    }

    @ParameterizedTest
    @ValueSource(strings = {"gdpr.pdf", "upt/gdpr.pdf"})
    void rejectsFilesOutsideTheLayout(String path) {
        assertThatThrownBy(() -> SourcePath.parse(path))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("<tenant>/<category>");
    }

    @Test
    void rejectsUnknownCategoryAndListsAllowedOnes() {
        assertThatThrownBy(() -> SourcePath.parse("upt/misc/x.pdf"))
                .isInstanceOf(InvalidDocumentException.class)
                .hasMessageContaining("external_regulation, accreditation_standard, internal_policy, audit_report");
    }

    @Test
    void rejectsTraversalAndBadTenant() {
        assertThatThrownBy(() -> SourcePath.parse("upt/../internal_policy/x.pdf"))
                .isInstanceOf(InvalidDocumentException.class);
        assertThatThrownBy(() -> SourcePath.parse("-bad/internal_policy/x.pdf"))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining("tenant");
    }

    @Test
    void rejectsNonPdfWithItsExtension() {
        assertThatThrownBy(() -> SourcePath.parse("upt/internal_policy/policy.docx"))
                .isInstanceOf(InvalidDocumentException.class).hasMessageContaining(".docx")
                .hasMessageContaining("only PDF");
    }
}
