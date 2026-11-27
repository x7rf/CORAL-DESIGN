package coral.worker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import coral.config.CoralProperties;

/** The end of one repair stage's time (FR-12, D-02). Gemini waits, retries and validator runs all count. */
public record Deadline(Instant end, Duration limit, Clock clock) {

    public static Deadline after(Duration limit, Clock clock) {
        return new Deadline(clock.instant().plus(limit), limit, clock);
    }

    /** Time left, never negative. */
    public Duration remaining() {
        Duration left = Duration.between(clock.instant(), end);
        return left.isNegative() ? Duration.ZERO : left;
    }

    /** Throws when the stage has used up its time. */
    public void check(String doing) {
        if (!clock.instant().isBefore(end)) {
            throw new StageFailure(exceeded(doing));
        }
    }

    public String exceeded(String doing) {
        return "stage time limit (" + CoralProperties.human(limit) + ") exceeded " + doing;
    }
}
