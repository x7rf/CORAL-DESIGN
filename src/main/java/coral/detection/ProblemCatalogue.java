package coral.detection;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import coral.lifecycle.RepairCycle;

/**
 * The read-only catalogue of known problem types (FR-03), loaded once at startup from catalogue/problem-types.yml.
 * Each entry has a detection rule (a regular expression) and the name of its targeted test in catalogue/tests.
 * A broken catalogue stops startup with a message naming the problem. CORAL never writes to the catalogue.
 */
@Component
public class ProblemCatalogue {

    /** Problem type for an unhandled error that matches no rule (FR-05). */
    public static final String UNMATCHED = RepairCycle.UNMATCHED;

    /** A known problem type. {@code testFile} is its targeted test, kept out of the bank's own suite (D-01). */
    public record ProblemType(String name, Pattern rule, String test, Path testFile) {
    }

    private static final Logger log = LoggerFactory.getLogger(ProblemCatalogue.class);
    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]{2,63}");
    private static final Pattern TEST = Pattern.compile("[A-Z][A-Za-z0-9_]*Test");

    private final List<ProblemType> types;

    @Autowired
    public ProblemCatalogue(TargetProperties target) {
        this(target.catalogue());
    }

    ProblemCatalogue(Path file) {
        this.types = load(file);
        log.info("Catalogue {}: {} problem type(s)", file, types.size());
        for (ProblemType type : types) {
            log.info("Catalogue entry {}: rule /{}/, test {}", type.name(), type.rule().pattern(), type.test());
        }
    }

    public List<ProblemType> types() {
        return types;
    }

    /** The entry with this name; empty for UNMATCHED or an unknown name. */
    public Optional<ProblemType> find(String name) {
        return types.stream().filter(t -> t.name().equals(name)).findFirst();
    }

    /** The first entry, in file order, whose rule is found in the text. */
    public Optional<ProblemType> match(String text) {
        return types.stream().filter(t -> t.rule().matcher(text).find()).findFirst();
    }

    private static List<ProblemType> load(Path file) {
        Object document;
        try (Reader reader = Files.newBufferedReader(file)) {
            document = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the catalogue " + file.toAbsolutePath() + ": " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IllegalStateException("The catalogue " + file + " is not valid YAML: " + e.getMessage(), e);
        }
        if (!(document instanceof List<?> entries)) {
            throw new IllegalStateException("The catalogue " + file + " must be a YAML list of problem types");
        }
        Path tests = file.toAbsolutePath().getParent().resolve("tests");
        List<ProblemType> types = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> fields)) {
                throw new IllegalStateException("Every catalogue entry needs name, detectionRule and test");
            }
            String name = text(fields, "name", file);
            String rule = text(fields, "detectionRule", file);
            String test = text(fields, "test", file);
            if (!NAME.matcher(name).matches() || UNMATCHED.equals(name)) {
                throw new IllegalStateException("Catalogue name '" + name + "' must be UPPER_SNAKE_CASE and not " + UNMATCHED);
            }
            if (!names.add(name)) {
                throw new IllegalStateException("Catalogue name " + name + " appears twice");
            }
            if (!TEST.matcher(test).matches() || !Files.isRegularFile(tests.resolve(test + ".java"))) {
                throw new IllegalStateException("Catalogue entry " + name + ": targeted test " + tests.resolve(test + ".java") + " not found");
            }
            try {
                types.add(new ProblemType(name, Pattern.compile(rule), test, tests.resolve(test + ".java")));
            } catch (PatternSyntaxException e) {
                throw new IllegalStateException("Catalogue entry " + name + ": detectionRule is not a valid regular expression: "
                        + e.getDescription(), e);
            }
        }
        return List.copyOf(types);
    }

    private static String text(Map<?, ?> fields, String key, Path file) {
        Object value = fields.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalStateException("A catalogue entry in " + file + " is missing '" + key + "'");
        }
        return s.trim();
    }
}
