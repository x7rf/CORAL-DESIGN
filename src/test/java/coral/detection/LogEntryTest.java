package coral.detection;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class LogEntryTest {

    private static final Instant AT = Instant.parse("2026-11-27T15:44:32.953558030Z");
    private static final Instant NOW = Instant.parse("2026-11-27T16:00:00Z");

    @Test
    void readsTheBanksJsonLinesWithTimeMessageAndStackTrace() {
        LogEntry entry = LogEntry.parse(BankLog.s1(AT), NOW);

        assertThat(entry.loggedAt()).isEqualTo(AT);
        assertThat(entry.level()).isEqualTo("ERROR");
        assertThat(entry.logger()).isEqualTo(BankLog.TOMCAT);
        assertThat(entry.message()).isEqualTo(BankLog.S1_MESSAGE);
        assertThat(entry.stackTrace()).isEqualTo(BankLog.S1_TRACE);
        assertThat(entry.exception()).isEqualTo("java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13");
        assertThat(entry.isUnhandledError()).isTrue();
    }

    @Test
    void aWarningWithAStackTraceWasHandled() {
        LogEntry warning = LogEntry.parse(BankLog.line(AT, "WARN", "bank.admin.Health", "retrying", "java.io.IOException: x\n\tat a.b(C.java:1)"), NOW);
        LogEntry error = LogEntry.parse(BankLog.line(AT, "ERROR", "bank.admin.Health", "no stack", null), NOW);

        assertThat(warning.isUnhandledError()).isFalse();
        assertThat(error.isUnhandledError()).isFalse();
        assertThat(error.isError()).isTrue();
    }

    @Test
    void aLineThatIsNotJsonIsKeptAsUnparsedWithTheCollectionTime() {
        LogEntry entry = LogEntry.parse("plain text from a startup script", NOW);

        assertThat(entry.level()).isEqualTo(LogEntry.UNPARSED);
        assertThat(entry.message()).isEqualTo("plain text from a startup script");
        assertThat(entry.loggedAt()).isEqualTo(NOW);
        assertThat(entry.isError()).isFalse();
        assertThat(LogEntry.parse("{\"message\":\"no time\"}", NOW).level()).isEqualTo(LogEntry.UNPARSED);
        assertThat(LogEntry.parse("", NOW).level()).isEqualTo(LogEntry.UNPARSED);
    }
}
