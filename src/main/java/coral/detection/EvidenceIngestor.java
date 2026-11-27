package coral.detection;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import coral.detection.EvidenceRepository.Cursor;
import coral.detection.ProblemCatalogue.ProblemType;
import coral.lifecycle.LifecycleService;
import coral.lifecycle.LifecycleService.Opening;

/**
 * Turns one log entry into evidence and, when the detection rules apply, a Detected cycle (FR-01, FR-03 to FR-05).
 * <ul>
 *   <li>An ERROR entry that matches a catalogue rule opens or joins a cycle of that problem type.</li>
 *   <li>An unhandled error (ERROR with a stack trace) that matches no rule opens or joins an UNMATCHED cycle.</li>
 *   <li>Every other entry is kept as evidence only.</li>
 * </ul>
 * The evidence row, any cycle it opens and the new reading position are saved in one transaction, so a crash or a
 * replay can never store an occurrence twice or open a second cycle for it.
 */
@Service
public class EvidenceIngestor {

    /** What happened to one entry. {@code cycleId} is null for evidence-only entries; nothing is stored for repeats. */
    public record Result(boolean stored, Long cycleId, String problemType, boolean openedCycle, Instant detectedAt) {
        static final Result ALREADY_STORED = new Result(false, null, null, false, null);
    }

    static final int MAX_MESSAGE = 1000;

    private final EvidenceRepository evidence;
    private final ProblemCatalogue catalogue;
    private final LifecycleService lifecycle;
    private final Clock clock;
    private final Pattern appFrame;

    public EvidenceIngestor(EvidenceRepository evidence, ProblemCatalogue catalogue, LifecycleService lifecycle,
                            TargetProperties target, Clock clock) {
        this.evidence = evidence;
        this.catalogue = catalogue;
        this.lifecycle = lifecycle;
        this.clock = clock;
        this.appFrame = Pattern.compile("^\\s*at (?:[\\w.$-]+/)*(" + Pattern.quote(target.appPackage())
                + "[\\w.$]*)\\.([\\w$<>]+)\\(", Pattern.MULTILINE);
    }

    @Transactional
    public Result ingest(String source, String occurrenceKey, LogEntry entry, Cursor next) {
        Instant now = clock.instant();
        if (evidence.exists(occurrenceKey)) {
            evidence.saveCursor(next, now);
            return Result.ALREADY_STORED;
        }
        String problemType = null;
        Long cycleId = null;
        Opening opening = null;
        Optional<ProblemType> known = entry.isError() ? catalogue.match(entry.searchableText()) : Optional.empty();
        if (known.isPresent()) {
            problemType = known.get().name();
            opening = lifecycle.openOrJoin(problemType, title(entry), errorMessage(entry), "Evidence matched " + problemType);
        } else if (entry.isUnhandledError()) {
            problemType = ProblemCatalogue.UNMATCHED;
            opening = lifecycle.openOrJoin(problemType, title(entry), errorMessage(entry),
                    "Unhandled error matched no catalogue rule");
        }
        if (opening != null) {
            cycleId = opening.cycle().id();
        }
        evidence.insert(occurrenceKey, source, entry, now, problemType, cycleId);
        evidence.saveCursor(next, now);
        boolean opened = opening != null && opening.opened();
        return new Result(true, cycleId, problemType, opened, opened ? opening.cycle().createdAt() : null);
    }

    /** D-09: the exception line (class and message) when there is a stack trace, otherwise the log message. */
    static String errorMessage(LogEntry entry) {
        String text = entry.exception() != null ? entry.exception() : entry.message();
        return clip(text.strip(), MAX_MESSAGE);
    }

    /** A short name for the cycle: the top frame in the target's own code and the exception, when known. */
    String title(LogEntry entry) {
        String exception = entry.exception();
        if (exception == null) {
            return clip(entry.message().strip(), 120);
        }
        String type = exception.contains(":") ? exception.substring(0, exception.indexOf(':')) : exception;
        String simpleType = type.substring(type.lastIndexOf('.') + 1).strip();
        Matcher frame = appFrame.matcher(entry.stackTrace());
        if (!frame.find()) {
            return "Unhandled " + simpleType;
        }
        String className = frame.group(1);
        if (className.contains("$$")) {
            className = className.substring(0, className.indexOf("$$"));
        }
        return className.substring(className.lastIndexOf('.') + 1) + "." + frame.group(2) + "() throws " + simpleType;
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
