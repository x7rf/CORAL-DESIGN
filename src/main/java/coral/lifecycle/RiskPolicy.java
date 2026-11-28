package coral.lifecycle;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * FR-13 and D-12: the risk of a validated patch, from the files the validator actually saw change, checked in order:
 * <ol>
 *   <li><b>High</b> if the fault is Unmatched (no targeted test proves the fix), or if a changed class name contains
 *   one of the configured money words (Account, Balance, Transfer, Payment), ignoring case;</li>
 *   <li><b>Medium</b> if more than one file changed;</li>
 *   <li><b>Low</b> otherwise.</li>
 * </ol>
 * The reason is saved with the patch and shown to the operator next to the diff.
 */
@Component
public class RiskPolicy {

    /** The money words, from coral.risk.money-class-names in config/coral.yml. */
    @ConfigurationProperties("coral.risk")
    public record Settings(List<String> moneyClassNames) {

        public Settings {
            moneyClassNames = moneyClassNames == null || moneyClassNames.isEmpty()
                    ? List.of("Account", "Balance", "Transfer", "Payment")
                    : moneyClassNames.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
        }
    }

    /** A risk level and the sentence that explains it. */
    public record Assessment(RiskLevel level, String reason) {
    }

    private final Settings settings;

    public RiskPolicy(Settings settings) {
        this.settings = settings;
    }

    public Assessment assess(boolean unmatched, List<String> changedFiles) {
        if (unmatched) {
            return new Assessment(RiskLevel.HIGH, "High: the fault is Unmatched, so no targeted test proves the fix");
        }
        for (String file : changedFiles) {
            String className = className(file);
            Optional<String> word = moneyWord(className);
            if (word.isPresent()) {
                return new Assessment(RiskLevel.HIGH, "High: changed class " + className + " matches the money rule '"
                        + word.get() + "'");
            }
        }
        if (changedFiles.size() > 1) {
            return new Assessment(RiskLevel.MEDIUM, "Medium: " + changedFiles.size() + " files changed ("
                    + String.join(", ", changedFiles.stream().map(RiskPolicy::className).toList()) + ")");
        }
        return new Assessment(RiskLevel.LOW, "Low: one file changed (" + (changedFiles.isEmpty() ? "none" : className(changedFiles.getFirst()))
                + ") and no money class");
    }

    private Optional<String> moneyWord(String className) {
        String lower = className.toLowerCase(Locale.ROOT);
        return settings.moneyClassNames().stream().filter(w -> lower.contains(w.toLowerCase(Locale.ROOT))).findFirst();
    }

    /** src/main/java/bank/admin/TransferService.java → TransferService. */
    static String className(String file) {
        String name = file.substring(file.lastIndexOf('/') + 1);
        return name.endsWith(".java") ? name.substring(0, name.length() - ".java".length()) : name;
    }
}
