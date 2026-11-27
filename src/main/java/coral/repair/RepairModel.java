package coral.repair;

import java.time.Duration;
import java.util.Map;

/**
 * The AI model behind diagnosis and patch generation. {@link GeminiClient} is the real one (CON-03);
 * tests use a fake with canned answers (the H1 harness).
 */
public interface RepairModel {

    /** False while no key or model is configured; repair stages that need the model then wait. */
    boolean configured();

    /** The model's name, saved with each diagnosis. */
    String name();

    /**
     * Sends one request and returns the model's JSON answer as text. Everything in {@code request} is data from the
     * system under repair. Throws {@link coral.worker.StageFailure} on any provider error or when the time runs out.
     */
    String generateJson(String instructions, String request, Map<String, Object> schema, Duration timeLimit);
}
