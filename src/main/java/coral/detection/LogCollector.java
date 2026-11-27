package coral.detection;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import coral.detection.EvidenceIngestor.Result;
import coral.detection.EvidenceRepository.Cursor;

/**
 * Reads new lines from the target's log file (FR-01). Only complete lines are read; a line still being written
 * waits for the next poll. Each line's occurrence key is the file's fingerprint plus the line's byte offset, and the
 * reading position is saved with each line's evidence, so a restart continues where it stopped and a replay from the
 * start stores nothing twice. A changed first line, or a file shorter than the saved position, means the file was
 * rotated or replaced, and it is read from the start.
 */
@Component
public class LogCollector {

    static final int MAX_LINE_BYTES = 4 * 1024 * 1024;
    static final int MAX_LINES_PER_POLL = 2000;
    private static final Logger log = LoggerFactory.getLogger(LogCollector.class);

    private final Path file;
    private final String source;
    private final EvidenceIngestor ingestor;
    private final EvidenceRepository evidence;
    private final Clock clock;
    private boolean replayPending;
    private boolean waitingReported;
    private String lastFailure;

    public LogCollector(TargetProperties target, EvidenceIngestor ingestor, EvidenceRepository evidence, Clock clock) {
        this.file = target.logFile();
        this.source = target.logFile().getFileName().toString();
        this.ingestor = ingestor;
        this.evidence = evidence;
        this.clock = clock;
        this.replayPending = target.replay();
    }

    /** Called every log-poll interval. Never throws, so the schedule keeps running. Returns the lines read. */
    public synchronized int poll() {
        try {
            int lines = readNewLines();
            lastFailure = null;
            return lines;
        } catch (NoSuchFileException e) {
            reportWaiting();
            return 0;
        } catch (IOException | RuntimeException e) {
            String failure = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (!failure.equals(lastFailure)) {
                log.error("Reading {} failed; retrying at the next poll", file, e);
                lastFailure = failure;
            }
            return 0;
        }
    }

    private int readNewLines() throws IOException {
        if (!Files.isRegularFile(file)) {
            reportWaiting();
            return 0;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            if (waitingReported) {
                log.info("Found the target log file {}", file);
                waitingReported = false;
            }
            long size = channel.size();
            byte[] firstLine = readLine(channel, 0);
            if (firstLine == null) {
                return 0; // empty file, or its first line is still being written
            }
            String fingerprint = sha256(firstLine);
            long offset = startOffset(fingerprint, size);
            int count = 0;
            InputStream in = new BufferedInputStream(Channels.newInputStream(channel.position(offset)), 64 * 1024);
            while (count < MAX_LINES_PER_POLL) {
                byte[] line = readLine(in);
                if (line == null) {
                    break;
                }
                long next = offset + line.length;
                LogEntry entry = LogEntry.parse(text(line), clock.instant());
                Result result = ingestor.ingest(source, fingerprint + ":" + offset, entry, new Cursor(source, fingerprint, next));
                report(result, entry);
                offset = next;
                count++;
            }
            return count;
        }
    }

    /** Where to continue: the saved position for this file, or the start for a new, rotated or replayed file. */
    private long startOffset(String fingerprint, long size) {
        Cursor saved = evidence.cursor(source).orElse(null);
        if (replayPending) {
            replayPending = false;
            log.info("Replay: reading {} from the start; entries already stored are skipped", file);
            return 0;
        }
        if (saved == null) {
            return 0;
        }
        if (!saved.fingerprint().equals(fingerprint) || saved.offset() > size) {
            log.info("{} was rotated or replaced; reading the new file from the start", file);
            return 0;
        }
        return saved.offset();
    }

    private void report(Result result, LogEntry entry) {
        if (result.openedCycle()) {
            Duration latency = Duration.between(entry.loggedAt(), result.detectedAt());
            log.info("Opened cycle #{} ({}) in Detected {} s after the log entry at {}", result.cycleId(),
                    result.problemType(), String.format("%.3f", latency.toMillis() / 1000.0), entry.loggedAt());
        } else if (result.cycleId() != null) {
            log.info("Attached a new occurrence to cycle #{} ({})", result.cycleId(), result.problemType());
        }
    }

    private void reportWaiting() {
        if (!waitingReported) {
            log.warn("Waiting for the target log file {}", file.toAbsolutePath());
            waitingReported = true;
        }
    }

    /** The line at {@code position}, including its newline, or null if no complete line is there yet. */
    private static byte[] readLine(FileChannel channel, long position) throws IOException {
        return readLine(new BufferedInputStream(Channels.newInputStream(channel.position(position)), 64 * 1024));
    }

    /**
     * Reads up to and including the next newline. Returns null at end of file without a newline (an incomplete line).
     * A line longer than MAX_LINE_BYTES is cut there, so one huge line cannot stop collection.
     */
    static byte[] readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream(512);
        int b;
        while ((b = in.read()) != -1) {
            line.write(b);
            if (b == '\n' || line.size() >= MAX_LINE_BYTES) {
                return line.toByteArray();
            }
        }
        return null;
    }

    private static String text(byte[] line) {
        int end = line.length;
        while (end > 0 && (line[end - 1] == '\n' || line[end - 1] == '\r')) {
            end--;
        }
        return new String(line, 0, end, StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
