package retrievalpre.query;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryNormalizerTest {

    private final QueryNormalizer normalizer = new QueryNormalizer(true, true, 2000);

    @ParameterizedTest(name = "\"{0}\" -> \"{1}\"")
    @CsvSource(delimiter = '|', textBlock = """
            What is the exam policy?                          | What is the exam policy
            What is the exam policy???                        | What is the exam policy
            What is the exam policy ? ?                       | What is the exam policy
            Please, what is GDPR?                             | what is GDPR
            PLEASE tell me what GDPR is                       | what GDPR is
            Can you tell me the retake rules?                 | the retake rules
            Could you please summarize the ethics code?       | summarize the ethics code
            Would you kindly explain to me Article 17?        | Article 17
            Hello! Could you please tell me who grades?       | who grades
            Hi, I would like to know the appeal deadline      | the appeal deadline
            I’d like to ask about Erasmus grants              | about Erasmus grants
            Te rog, care este termenul de contestație?        | care este termenul de contestație
            Vă rog frumos să verificați nota                  | să verificați nota
            Poți să-mi spui ce este ARACIS?                   | ce este ARACIS
            Puteți să îmi explicați articolul 5?              | articolul 5
            Poti sa-mi spui regulile de examen?               | regulile de examen
            Îmi poți spune cine aprobă bugetul?               | cine aprobă bugetul
            Spune-mi, te rog, ce prevede carta?               | ce prevede carta
            Aș dori să știu data limită                       | data limită
            Bună ziua, care sunt criteriile?                  | care sunt criteriile
            """)
    void stripsPolitePrefixesAndTrailingQuestionMarks(String input, String expected) {
        assertThat(normalizer.normalize(input).normalized()).isEqualTo(expected);
    }

    /** Text that only looks like a prefix, and question marks that are not at the end. */
    @ParameterizedTest
    @ValueSource(strings = {
            "Can you retake an exam twice",
            "May I appeal a grade",
            "Pleasure and hospitality studies accreditation",
            "Bună practică în evaluare",
            "Hi-tech laboratory rules",
            "Kindly-worded complaints policy",
            "What does 'please' mean in section 2",
            "Is ?id= a valid parameter in the form",
            "please",
            "Te rog",
            "???"
    })
    void leavesOtherTextAlone(String input) {
        assertThat(normalizer.normalize(input).normalized()).isEqualTo(input);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Hello, please, can you tell me please what is GDPR ??? ",
            "te rog te rog   spune-mi regulile?",
            "please please please?",
            "tell me ?",
            "a​ \u0000 b?",
            "Salut! Poti sa mi spui cand e sesiunea?"
    })
    void normalizingTwiceChangesNothing(String input) {
        String once = normalizer.normalize(input).normalized();

        assertThat(normalizer.normalize(once).normalized()).isEqualTo(once);
    }

    @Test
    void cleansInvisibleCharactersWhitespaceAndUnicodeForm() {
        // A zero-width space, a tab, a no-break space, a line break, and "a" followed by a combining breve.
        String input = "  exam​\trules \n in Romănia ";

        assertThat(normalizer.normalize(input).normalized()).isEqualTo("exam rules in Romănia");
    }

    @Test
    void keepsTheOriginalQuery() {
        NormalizedQuery result = normalizer.normalize("  Please, what is GDPR?  ");

        assertThat(result.original()).isEqualTo("  Please, what is GDPR?  ");
        assertThat(result.normalized()).isEqualTo("what is GDPR");
    }

    @Test
    void runsTheRulesInAFixedOrder() {
        assertThat(normalizer.ruleNames()).containsExactly("remove-invisible", "unicode-nfc",
                "collapse-whitespace", "strip-polite-prefixes", "trim-question-marks");
    }

    @Test
    void optionalRulesCanBeSwitchedOff() {
        var plain = new QueryNormalizer(false, false, 2000);

        assertThat(plain.normalize(" Please  help? ").normalized()).isEqualTo("Please help?");
        assertThat(plain.ruleNames()).doesNotContain("strip-polite-prefixes", "trim-question-marks");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "​​", "\n\t"})
    void rejectsAQueryWithNoText(String input) {
        assertThatThrownBy(() -> normalizer.normalize(input)).isInstanceOf(InvalidQueryException.class);
    }

    @Test
    void rejectsAQueryOverTheLengthCap() {
        var small = new QueryNormalizer(true, true, 10);

        assertThat(small.normalize("a".repeat(10)).normalized()).hasSize(10);
        assertThatThrownBy(() -> small.normalize("a".repeat(11)))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("limit is 10");
    }
}
