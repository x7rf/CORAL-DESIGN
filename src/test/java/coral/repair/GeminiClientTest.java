package coral.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

import coral.worker.StageFailure;

class GeminiClientTest {

    @Test
    void withoutAKeyOrModelNothingIsSent() {
        assertThat(new GeminiClient("", "gemini-3.8-flash").configured()).isFalse();
        assertThat(new GeminiClient("synthetic-not-a-key", " ").configured()).isFalse();
        assertThat(new GeminiClient("synthetic-not-a-key", "gemini-3.8-flash").configured()).isTrue();
        assertThatThrownBy(() -> new GeminiClient("", "").generateJson("i", "r", Map.of(), Duration.ofSeconds(5)))
                .isInstanceOf(StageFailure.class).hasMessage("Gemini is not configured");
    }
}
