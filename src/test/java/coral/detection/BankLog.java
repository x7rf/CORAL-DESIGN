package coral.detection;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

/** Writes log lines in the bank's format (Spring Boot structured logging, Logstash field names). */
public final class BankLog {

    public static final String TOMCAT = "org.apache.catalina.core.ContainerBase.[Tomcat].[localhost].[/].[dispatcherServlet]";

    /** The real S1 stack trace from the bank, shortened. */
    public static final String S1_TRACE = """
            java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13
            \tat java.base/java.time.temporal.ValueRange.checkValidValue(ValueRange.java:319)
            \tat java.base/java.time.temporal.ChronoField.checkValidValue(ChronoField.java:718)
            \tat java.base/java.time.LocalDate.of(LocalDate.java:273)
            \tat bank.admin.StatementService.periodEnd(StatementService.java:51)
            \tat bank.admin.StatementService.statement(StatementService.java:30)
            \tat bank.admin.AdminPages.statement(AdminPages.java:171)
            \tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
            \tat java.base/java.lang.reflect.Method.invoke(Method.java:580)
            \tat org.springframework.web.method.support.InvocableHandlerMethod.doInvoke(InvocableHandlerMethod.java:258)
            """;

    public static final String S1_MESSAGE = "Servlet.service() for servlet [dispatcherServlet] in context with path [] threw exception "
            + "[Request processing failed: java.time.DateTimeException: Invalid value for MonthOfYear (valid values 1 - 12): 13] with root cause";

    private BankLog() {
    }

    public static String line(Instant at, String level, String logger, String message, String stackTrace) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("@timestamp", at.atOffset(ZoneOffset.ofHours(3)).toString());
        entry.put("@version", "1");
        entry.put("message", message);
        entry.put("logger_name", logger);
        entry.put("thread_name", "http-nio-0.0.0.0-8000-exec-1");
        entry.put("level", level);
        entry.put("level_value", 40000);
        if (stackTrace != null) {
            entry.put("stack_trace", stackTrace);
        }
        return JsonMapper.shared().writeValueAsString(entry);
    }

    public static String s1(Instant at) {
        return line(at, "ERROR", TOMCAT, S1_MESSAGE, S1_TRACE);
    }

    /** An unhandled error outside the catalogue, made unique by {@code tag} (letters only, see TestDatabase.uniqueTag). */
    public static String unmatched(Instant at, String tag) {
        String exception = "java.lang.IndexOutOfBoundsException: toIndex = 5 " + tag;
        return line(at, "ERROR", TOMCAT, "Servlet.service() threw exception [" + exception + "] with root cause",
                exception + "\n\tat java.base/java.util.ArrayList.subList(ArrayList.java:1190)\n"
                        + "\tat bank.admin.ReportService.topCustomers(ReportService.java:27)\n"
                        + "\tat bank.admin.AdminPages.topCustomers(AdminPages.java:182)\n");
    }

    public static void append(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
