package coral.repair;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import coral.worker.StageFailure;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reproducible test patches in place of Gemini, for deterministic release-path runs when the Gemini service is not
 * available (coral.repair.model=scripted, CORAL_REPAIR_MODEL=scripted in Compose). Never the default. Each JSON file in
 * the folder (scenarios/test-patches) holds a "match" text and canned "diagnosis" and "patch" answers; the first file
 * whose match text appears in a request answers it. Diagnoses and patches are checked and validated exactly like
 * Gemini's, and every diagnosis records this model's name, so the history shows they were scripted.
 */
@Component
@ConditionalOnProperty(name = "coral.repair.model", havingValue = "scripted")
public class ScriptedRepairModel implements RepairModel {

    private static final Logger log = LoggerFactory.getLogger(ScriptedRepairModel.class);
    public static final String NAME = "scripted test patches (not Gemini)";

    private record Script(String file, String match, JsonNode diagnosis, JsonNode patch) {
    }

    private final List<Script> scripts = new ArrayList<>();

    public ScriptedRepairModel(@Value("${coral.repair.scripted-dir:test-patches}") Path folder) throws IOException {
        if (!Files.isDirectory(folder)) {
            throw new IllegalStateException("coral.repair.model=scripted, but the test patch folder " + folder + " does not exist");
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
                JsonNode json = JsonMapper.shared().readTree(Files.readString(file));
                scripts.add(new Script(file.getFileName().toString(), json.get("match").stringValue(), json.get("diagnosis"),
                        json.get("patch")));
            }
        }
        log.warn("Repair model: {} from {} ({} scripts). Gemini is not used.", NAME, folder, scripts.size());
    }

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String generateJson(String instructions, String request, Map<String, Object> schema, Duration timeLimit) {
        boolean patchStep = instructions.contains("patch step");
        for (Script script : scripts) {
            if (request.contains(script.match())) {
                JsonNode answer = patchStep ? script.patch() : script.diagnosis();
                if (answer == null) {
                    break;
                }
                log.info("Scripted {} answer from {}", patchStep ? "patch" : "diagnosis", script.file());
                return answer.toString();
            }
        }
        throw new StageFailure("no scripted test patch matches this " + (patchStep ? "patch" : "diagnosis") + " request");
    }
}
