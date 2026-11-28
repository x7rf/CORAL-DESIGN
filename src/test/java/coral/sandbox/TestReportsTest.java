package coral.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import coral.sandbox.TestReports.Outcome;
import coral.worker.StageFailure;

class TestReportsTest {

    @Test
    void readsPassedFailedErroredAndSkippedTests(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("TEST-bank.admin.X.xml"), """
                <?xml version="1.0" encoding="UTF-8"?>
                <testsuite name="bank.admin.X" tests="4">
                  <testcase classname="bank.admin.X" name="passes"/>
                  <testcase classname="bank.admin.X" name="fails"><failure message="expected 1" type="org.opentest4j.AssertionFailedError">trace</failure></testcase>
                  <testcase classname="bank.admin.X" name="errors"><error message="boom" type="java.lang.IllegalStateException">java.lang.IllegalStateException: boom</error></testcase>
                  <testcase classname="bank.admin.X" name="skipped"><skipped/></testcase>
                </testsuite>""");
        Files.writeString(dir.resolve("other.txt"), "ignored");

        var cases = TestReports.read(dir);

        assertThat(cases).extracting(TestReports.TestCase::outcome)
                .containsExactly(Outcome.PASSED, Outcome.FAILED, Outcome.FAILED, Outcome.SKIPPED);
        assertThat(cases.get(2).failureText()).startsWith("java.lang.IllegalStateException: boom\n");
        assertThat(TestReports.read(dir.resolve("missing"))).isEmpty();
    }

    @Test
    void aReportWithADoctypeIsRefused(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("TEST-evil.xml"), """
                <?xml version="1.0"?>
                <!DOCTYPE testsuite [<!ENTITY x SYSTEM "file:///etc/passwd">]>
                <testsuite><testcase classname="a" name="&x;"/></testsuite>""");
        assertThatThrownBy(() -> TestReports.read(dir)).isInstanceOf(StageFailure.class).hasMessageContaining("unreadable test report");
    }

    @Test
    void aReportWithFewerTestCasesThanItDeclaresIsUnreadable(@org.junit.jupiter.api.io.TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("TEST-cut.xml"), "<testsuite name=\"bank.admin.X\" tests=\"3\"><testcase classname=\"bank.admin.X\" name=\"a\"/></testsuite>");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> TestReports.read(folder))
                .isInstanceOf(coral.worker.StageFailure.class).hasMessageContaining("declares 3 tests but contains 1");
    }

    @Test
    void anOversizedReportIsUnreadableRatherThanSkipped(@org.junit.jupiter.api.io.TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("TEST-big.xml"), "<testsuite>" + " ".repeat((int) TestReports.MAX_REPORT_BYTES) + "</testsuite>");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> TestReports.read(folder))
                .isInstanceOf(coral.worker.StageFailure.class).hasMessageContaining("larger than");
    }
}
