package coral.web;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A unified diff prepared for the diff viewer (docs/design.md §5): one block per file with its added and removed line
 * counts, and every line with its old and new line numbers and kind. The text is shown as written; Thymeleaf escapes it.
 */
public final class DiffView {

    /** kind is add, del, ctx or hunk. A hunk line carries the "@@ … @@" header in {@code text}. */
    public record Line(String kind, Integer oldNo, Integer newNo, String text) {
    }

    public record FileDiff(String path, int added, int removed, List<Line> lines) {

        /** The class name, such as StatementService, for labels. */
        public String fileName() {
            return path.substring(path.lastIndexOf('/') + 1);
        }
    }

    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");

    private DiffView() {
    }

    public static List<FileDiff> parse(String diff) {
        List<FileDiff> files = new ArrayList<>();
        if (diff == null || diff.isBlank()) {
            return files;
        }
        String path = null;
        List<Line> lines = null;
        int added = 0;
        int removed = 0;
        int oldNo = 0;
        int newNo = 0;
        String[] raw = diff.split("\n", -1);
        for (int i = 0; i < raw.length; i++) {
            String line = raw[i];
            if (line.startsWith("--- ") && i + 1 < raw.length && raw[i + 1].startsWith("+++ ")) {
                if (path != null) {
                    files.add(new FileDiff(path, added, removed, lines));
                }
                path = strip(raw[i + 1].substring(4));
                lines = new ArrayList<>();
                added = 0;
                removed = 0;
                i++;
                continue;
            }
            if (lines == null) {
                continue; // text before the first file header
            }
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                oldNo = Integer.parseInt(hunk.group(1));
                newNo = Integer.parseInt(hunk.group(2));
                lines.add(new Line("hunk", null, null, line));
            } else if (line.startsWith("+")) {
                lines.add(new Line("add", null, newNo++, line.substring(1)));
                added++;
            } else if (line.startsWith("-")) {
                lines.add(new Line("del", oldNo++, null, line.substring(1)));
                removed++;
            } else if (line.startsWith("\\")) {
                lines.add(new Line("hunk", null, null, line));
            } else if (i == raw.length - 1 && line.isEmpty()) {
                break; // the newline at the end of the diff
            } else {
                lines.add(new Line("ctx", oldNo++, newNo++, line.startsWith(" ") ? line.substring(1) : line));
            }
        }
        if (path != null) {
            files.add(new FileDiff(path, added, removed, lines));
        }
        if (files.isEmpty()) {
            // No file headers: still mark added and removed lines, without line numbers.
            List<Line> plain = new ArrayList<>();
            int plus = 0;
            int minus = 0;
            for (String line : raw) {
                if (line.startsWith("+")) {
                    plain.add(new Line("add", null, null, line.substring(1)));
                    plus++;
                } else if (line.startsWith("-")) {
                    plain.add(new Line("del", null, null, line.substring(1)));
                    minus++;
                } else {
                    plain.add(new Line(line.startsWith("@@") ? "hunk" : "ctx", null, null, line));
                }
            }
            files.add(new FileDiff("(diff)", plus, minus, plain));
        }
        return files;
    }

    /** "b/src/main/java/X.java" (with an optional tab and timestamp) to "src/main/java/X.java". */
    private static String strip(String header) {
        String path = header.split("\t")[0].strip();
        return path.startsWith("a/") || path.startsWith("b/") ? path.substring(2) : path;
    }

    public static int added(List<FileDiff> files) {
        return files.stream().mapToInt(FileDiff::added).sum();
    }

    public static int removed(List<FileDiff> files) {
        return files.stream().mapToInt(FileDiff::removed).sum();
    }
}
