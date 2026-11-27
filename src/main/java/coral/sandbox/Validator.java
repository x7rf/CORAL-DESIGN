package coral.sandbox;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Runs the trusted harness once, in isolation, on a prepared job folder: CORAL fills {@code job/input} and reads
 * {@code job/output} (see validator/validate.sh). {@link DockerValidator} is the real one; tests use a fake.
 */
public interface Validator {

    /**
     * @param timedOut the run was stopped at the time limit
     * @param error    why the validator itself could not run (Docker unavailable, image missing), or null
     * @param console  the end of the harness's console output
     */
    record Run(boolean timedOut, String error, String console) {
    }

    Run run(Path job, Duration timeLimit);
}
