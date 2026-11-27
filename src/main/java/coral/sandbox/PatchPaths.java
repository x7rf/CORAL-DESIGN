package coral.sandbox;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The files a unified diff touches, and which of them a candidate may change (D-13): only application source,
 * {@code src/main/java/**}{@code .java}. Tests, build files, dependencies, resources and the harness are protected.
 * The validator checks the same rule again from file checksums after applying the patch.
 */
public final class PatchPaths {

    static final String ALLOWED_PREFIX = "src/main/java/";

    private PatchPaths() {
    }

    /** Paths named in the diff's ---/+++ headers, without a/ and b/ prefixes, in order of appearance. */
    public static List<String> files(String diff) {
        Set<String> files = new LinkedHashSet<>();
        String[] lines = diff.split("\r?\n");
        for (int i = 0; i + 1 < lines.length; i++) {
            if (lines[i].startsWith("--- ") && lines[i + 1].startsWith("+++ ")) {
                String before = path(lines[i].substring(4));
                String after = path(lines[i + 1].substring(4));
                files.add(after != null ? after : before);
            }
        }
        files.remove(null);
        return List.copyOf(files);
    }

    /** The paths a candidate may not change. */
    public static List<String> forbidden(List<String> files) {
        List<String> forbidden = new ArrayList<>();
        for (String file : files) {
            boolean allowed = file.startsWith(ALLOWED_PREFIX) && file.endsWith(".java")
                    && !file.contains("..") && !file.contains("\\");
            if (!allowed) {
                forbidden.add(file);
            }
        }
        return forbidden;
    }

    private static String path(String header) {
        String p = header.split("\t")[0].trim();
        if (p.equals("/dev/null")) {
            return null;
        }
        return p.startsWith("a/") || p.startsWith("b/") ? p.substring(2) : p;
    }
}
