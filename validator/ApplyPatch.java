import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Applies a unified diff to a source tree, inside the validator. Part of the trusted harness, not of the candidate.
 *
 *   java ApplyPatch.java candidate.diff source-folder
 *
 * For each hunk, the old lines (context and removed lines) are looked up in the file, nearest to the line number the
 * hunk states, and replaced by the new lines (context and added lines). Line numbers may be off, as they often are in
 * model output; the text must match, ignoring trailing spaces. Paths must stay inside the source folder.
 * Which paths a candidate may change is checked afterwards by validate.sh, from file checksums.
 */
public class ApplyPatch {

    record Hunk(int oldStart, List<String> oldLines, List<String> newLines) {
    }

    public static void main(String[] args) throws IOException {
        List<String> diff = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);
        Path root = Path.of(args[1]).toRealPath();
        int files = 0;
        int i = 0;
        while (i < diff.size()) {
            if (!(diff.get(i).startsWith("--- ") && i + 1 < diff.size() && diff.get(i + 1).startsWith("+++ "))) {
                i++;
                continue;
            }
            String oldPath = path(diff.get(i).substring(4));
            String newPath = path(diff.get(i + 1).substring(4));
            i += 2;
            List<Hunk> hunks = new ArrayList<>();
            while (i < diff.size() && diff.get(i).startsWith("@@")) {
                int oldStart = Integer.parseInt(diff.get(i).replaceAll("^@@ -(\\d+).*", "$1"));
                List<String> oldLines = new ArrayList<>();
                List<String> newLines = new ArrayList<>();
                i++;
                while (i < diff.size() && !diff.get(i).startsWith("@@") && !diff.get(i).startsWith("--- ")
                        && !diff.get(i).startsWith("diff ")) {
                    String line = diff.get(i++);
                    if (line.isEmpty()) line = " "; // a blank context line whose leading space was dropped
                    char kind = line.charAt(0);
                    String text = line.substring(1);
                    if (kind == ' ' || kind == '-') oldLines.add(text);
                    if (kind == ' ' || kind == '+') newLines.add(text);
                }
                hunks.add(new Hunk(oldStart, oldLines, newLines));
            }
            apply(root, oldPath, newPath, hunks);
            files++;
        }
        if (files == 0) {
            fail("the patch contains no file changes (expected ---/+++ headers and @@ hunks)");
        }
        System.out.println("Applied changes to " + files + " file(s)");
    }

    private static void apply(Path root, String oldPath, String newPath, List<Hunk> hunks) throws IOException {
        if (newPath == null) { // deleted file
            Files.delete(inside(root, oldPath));
            return;
        }
        Path file = inside(root, newPath);
        List<String> lines = oldPath == null ? new ArrayList<>() : new ArrayList<>(Files.readAllLines(inside(root, oldPath)));
        int from = 0;
        for (int h = 0; h < hunks.size(); h++) {
            Hunk hunk = hunks.get(h);
            int at = find(lines, hunk.oldLines(), Math.max(0, hunk.oldStart() - 1), from);
            if (at < 0) {
                fail("hunk " + (h + 1) + " for " + newPath + " does not match the source (its old lines were not found)");
            }
            for (int k = 0; k < hunk.oldLines().size(); k++) lines.remove(at);
            lines.addAll(at, hunk.newLines());
            from = at + hunk.newLines().size();
        }
        Files.createDirectories(file.getParent());
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** The index where {@code block} occurs at or after {@code from}, nearest to {@code hint}; -1 if it does not. */
    private static int find(List<String> lines, List<String> block, int hint, int from) {
        int best = -1;
        for (int start = from; start + block.size() <= lines.size(); start++) {
            if (matches(lines, block, start) && (best < 0 || Math.abs(start - hint) < Math.abs(best - hint))) {
                best = start;
            }
        }
        return block.isEmpty() ? Math.min(Math.max(hint, from), lines.size()) : best;
    }

    private static boolean matches(List<String> lines, List<String> block, int start) {
        for (int k = 0; k < block.size(); k++) {
            if (!lines.get(start + k).stripTrailing().equals(block.get(k).stripTrailing())) return false;
        }
        return true;
    }

    /** The path in a ---/+++ header without its a/ or b/ prefix and any timestamp; null for /dev/null. */
    private static String path(String header) {
        String p = header.split("\t")[0].trim();
        if (p.equals("/dev/null")) return null;
        return p.startsWith("a/") || p.startsWith("b/") ? p.substring(2) : p;
    }

    private static Path inside(Path root, String relative) {
        Path resolved = root.resolve(relative).normalize();
        if (relative.startsWith("/") || !resolved.startsWith(root)) {
            fail("path outside the source folder: " + relative);
        }
        return resolved;
    }

    private static void fail(String message) {
        System.out.println("Patch not applied: " + message);
        System.exit(1);
    }
}
