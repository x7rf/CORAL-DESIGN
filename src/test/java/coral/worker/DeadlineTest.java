package coral.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class DeadlineTest {

    @Test
    void aStageHasItsLimitAndThenFails() {
        Instant start = Instant.parse("2026-11-27T10:00:00Z");
        Deadline deadline = Deadline.after(Duration.ofMinutes(5), Clock.fixed(start, ZoneOffset.UTC));
        assertThat(deadline.remaining()).isEqualTo(Duration.ofMinutes(5));
        deadline.check("while testing");

        Deadline late = new Deadline(deadline.end(), deadline.limit(), Clock.fixed(start.plusSeconds(301), ZoneOffset.UTC));
        assertThat(late.remaining()).isZero();
        assertThatThrownBy(() -> late.check("while waiting for Gemini"))
                .isInstanceOf(StageFailure.class).hasMessage("stage time limit (5m) exceeded while waiting for Gemini");
    }
}
