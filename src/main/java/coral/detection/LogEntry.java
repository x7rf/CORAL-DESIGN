package coral.detection;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One entry from the target's log file. The bank writes one JSON object per line with Logstash field names:
 * {@code @timestamp}, {@code level}, {@code logger_name}, {@code thread_name}, {@code message} and, for an
 * exception, {@code stack_trace}. A line that is not such an object is kept with level UNPARSED.
 */
public record LogEntry(Instant loggedAt, String level, String logger, String thread, String message, String stackTrace) {

    public static final String UNPARSED = "UNPARSED";
    static final int MAX_TEXT = 64 * 1024;

    /** The stack trace's first line, such as {@code java.lang.IllegalStateException: message}. */
    public String exception() {
        if (stackTrace == null) {
            return null;
        }
        String first = stackTrace.lines().findFirst().orElse("").trim();
        return first.isEmpty() ? null : first;
    }

    /** An unhandled error is an ERROR entry with a stack trace (FR-04). A WARN with a stack trace was handled. */
    public boolean isUnhandledError() {
        return isError() && stackTrace != null;
    }

    public boolean isError() {
        return "ERROR".equals(level);
    }

    /** What catalogue rules are searched in: the message and the stack trace. */
    public String searchableText() {
        return stackTrace == null ? message : message + "\n" + stackTrace;
    }

    /** Reads one log line. {@code now} is used as the time of a line that has none. */
    public static LogEntry parse(String line, Instant now) {
        try {
            JsonNode node = JsonMapper.shared().readTree(line);
            String timestamp = string(node, "@timestamp");
            String message = string(node, "message");
            if (timestamp != null && message != null) {
                String level = string(node, "level");
                return new LogEntry(OffsetDateTime.parse(timestamp).toInstant(), level == null ? "INFO" : level,
                        string(node, "logger_name"), string(node, "thread_name"), clip(message),
                        clip(string(node, "stack_trace")));
            }
        } catch (JacksonException | DateTimeParseException e) {
            // fall through: keep the raw line as evidence
        }
        return new LogEntry(now, UNPARSED, null, null, clip(line), null);
    }

    private static String string(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() ? value.stringValue() : null;
    }

    private static String clip(String text) {
        if (text == null || text.length() <= MAX_TEXT) {
            return text;
        }
        return text.substring(0, MAX_TEXT) + "\n… (clipped at " + MAX_TEXT + " characters)";
    }
}
