package coral.web;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Prepares a stack trace for the Cycle History page: the exception lines, every frame in the bank's own code in bold,
 * the library frames leading to the first bank frame, and the remaining library frames folded into one line.
 */
public final class EvidenceView {

    public record Frame(String text, String kind) {
    }

    private EvidenceView() {
    }

    public static List<Frame> frames(String stackTrace, String appPackage) {
        Pattern app = Pattern.compile("^at (?:[\\w.$-]+/)*" + Pattern.quote(appPackage));
        List<Frame> frames = new ArrayList<>();
        boolean seenApp = false;
        int hidden = 0;
        for (String raw : stackTrace.split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith("at ")) {
                hidden = flush(frames, hidden);
                frames.add(new Frame(line, "ex"));
                seenApp = false;
            } else if (app.matcher(line).find()) {
                hidden = flush(frames, hidden);
                frames.add(new Frame("   " + line, "app"));
                seenApp = true;
            } else if (!seenApp) {
                frames.add(new Frame("   " + line, "lib"));
            } else {
                hidden++;
            }
        }
        flush(frames, hidden);
        return frames;
    }

    private static int flush(List<Frame> frames, int hidden) {
        if (hidden > 0) {
            frames.add(new Frame("   … " + hidden + " framework frame" + (hidden == 1 ? "" : "s") + " hidden", "lib"));
        }
        return 0;
    }
}
