package coral.worker;

/**
 * A repair stage could not finish: an unusable Gemini answer, a provider error, a validator problem or the stage
 * time limit. The stage records it as one failed attempt (FR-11, FR-12, D-13).
 */
public class StageFailure extends RuntimeException {

    public StageFailure(String reason) {
        super(reason);
    }

    public StageFailure(String reason, Throwable cause) {
        super(reason, cause);
    }
}
