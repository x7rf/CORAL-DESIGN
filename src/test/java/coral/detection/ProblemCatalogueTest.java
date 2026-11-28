package coral.detection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProblemCatalogueTest {

    private static final Path REPO_CATALOGUE = Path.of("catalogue", "problem-types.yml");

    @Test
    void theRepositoryCatalogueHasTheS1AndS2EntriesWithTheirRulesAndTargetedTests() {
        ProblemCatalogue catalogue = new ProblemCatalogue(REPO_CATALOGUE);

        assertThat(catalogue.types()).extracting(ProblemCatalogue.ProblemType::name)
                .containsExactly("STATEMENT_MONTH_ROLLOVER", "TRANSFER_FEE_DIVISION");
        assertThat(catalogue.types()).extracting(ProblemCatalogue.ProblemType::test)
                .containsExactly("StatementMonthRolloverTest", "TransferFeeDivisionTest");
        assertThat(catalogue.match("java.lang.ArithmeticException: Non-terminating decimal expansion; no exact representable "
                + "decimal result.\n\tat bank.admin.TransferService.fee(TransferService.java:16)"))
                .map(ProblemCatalogue.ProblemType::name).contains("TRANSFER_FEE_DIVISION");
        assertThat(catalogue.match("java.lang.ArithmeticException: / by zero")).isEmpty();
        assertThat(catalogue.match(BankLog.S1_MESSAGE + "\n" + BankLog.S1_TRACE)).map(ProblemCatalogue.ProblemType::name)
                .contains("STATEMENT_MONTH_ROLLOVER");
        assertThat(catalogue.match("java.lang.IndexOutOfBoundsException: toIndex = 5")).isEmpty();
        assertThat(catalogue.match("java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 14")).isEmpty();
    }

    @Test
    void aBrokenCatalogueStopsStartupWithAClearMessage(@TempDir Path dir) throws IOException {
        Files.createDirectories(dir.resolve("tests"));
        Files.writeString(dir.resolve("tests/GoodTest.java"), "class GoodTest {}");

        assertThatThrownBy(() -> load(dir, "- name: GOOD_ONE\n  detectionRule: 'x'\n  test: MissingTest\n"))
                .hasMessageContaining("MissingTest.java not found");
        assertThatThrownBy(() -> load(dir, "- name: GOOD_ONE\n  detectionRule: '([a'\n  test: GoodTest\n"))
                .hasMessageContaining("not a valid regular expression");
        assertThatThrownBy(() -> load(dir, "- name: UNMATCHED\n  detectionRule: 'x'\n  test: GoodTest\n"))
                .hasMessageContaining("not UNMATCHED");
        assertThatThrownBy(() -> load(dir, "- name: GOOD_ONE\n  detectionRule: 'x'\n  test: GoodTest\n"
                + "- name: GOOD_ONE\n  detectionRule: 'y'\n  test: GoodTest\n")).hasMessageContaining("appears twice");
        assertThatThrownBy(() -> load(dir, "- name: GOOD_ONE\n  test: GoodTest\n")).hasMessageContaining("missing 'detectionRule'");
        assertThatThrownBy(() -> load(dir, "name: GOOD_ONE\n")).hasMessageContaining("must be a YAML list");
        assertThatThrownBy(() -> new ProblemCatalogue(dir.resolve("absent.yml"))).hasMessageContaining("Cannot read the catalogue");
        assertThat(load(dir, "- name: GOOD_ONE\n  detectionRule: 'x'\n  test: GoodTest\n").types()).hasSize(1);
    }

    private static ProblemCatalogue load(Path dir, String yaml) throws IOException {
        Path file = dir.resolve("problem-types.yml");
        Files.writeString(file, yaml);
        return new ProblemCatalogue(file);
    }
}
