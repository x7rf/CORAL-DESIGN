package coral.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/** FR-29: the four settings have units and are checked when CORAL starts. */
class CoralPropertiesTest {

    @EnableConfigurationProperties(CoralProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    private static final String[] VALID = {
            "coral.health-check-interval=10s", "coral.attempt-limit=3", "coral.stage-time-limit=5m", "coral.observation-period=2m"};

    @Test
    void validSettingsBindWithTheirUnits() {
        runner.withPropertyValues(VALID).run(context -> {
            CoralProperties p = context.getBean(CoralProperties.class);
            assertThat(p.healthCheckInterval()).isEqualTo(Duration.ofSeconds(10));
            assertThat(p.attemptLimit()).isEqualTo(3);
            assertThat(p.stageTimeLimit()).isEqualTo(Duration.ofMinutes(5));
            assertThat(p.observationPeriod()).isEqualTo(Duration.ofMinutes(2));
            assertThat(p.displayTimeZone()).isEqualTo(ZoneId.of("UTC"));
        });
    }

    @Test
    void aBareNumberMeansSeconds() {
        runner.withPropertyValues(VALID).withPropertyValues("coral.health-check-interval=15")
                .run(context -> assertThat(context.getBean(CoralProperties.class).healthCheckInterval()).isEqualTo(Duration.ofSeconds(15)));
    }

    @Test
    void outOfRangeValuesStopStartupWithAClearMessage() {
        assertStartupFails("coral.attempt-limit=0", "coral.attempt-limit must be between 1 and 10 (was 0)");
        assertStartupFails("coral.attempt-limit=11", "coral.attempt-limit must be between 1 and 10 (was 11)");
        assertStartupFails("coral.health-check-interval=0s", "coral.health-check-interval must be between 1s and 10m (was 0s)");
        assertStartupFails("coral.stage-time-limit=5s", "coral.stage-time-limit must be between 10s and 1h (was 5s)");
        assertStartupFails("coral.observation-period=5s", "coral.observation-period must be between 10s and 1h (was 5s)");
        assertStartupFails("coral.observation-period=2h", "coral.observation-period must be between 10s and 1h (was 2h)");
    }

    @Test
    void aMissingSettingStopsStartup() {
        runner.withPropertyValues("coral.health-check-interval=10s", "coral.attempt-limit=3", "coral.stage-time-limit=5m")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .rootCause().hasMessageContaining("coral.observation-period is missing: set it in config/coral.yml"));
    }

    @Test
    void theCommittedConfigFileIsValid() throws IOException {
        StandardEnvironment env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("coral.yml", new FileSystemResource("config/coral.yml"))
                .forEach(env.getPropertySources()::addFirst);
        CoralProperties p = new Binder(ConfigurationPropertySources.get(env)).bind("coral", CoralProperties.class).get();
        assertThat(p.healthCheckInterval()).isEqualTo(Duration.ofSeconds(10));
        assertThat(p.attemptLimit()).isEqualTo(3);
        assertThat(p.stageTimeLimit()).isEqualTo(Duration.ofMinutes(5));
        assertThat(p.observationPeriod()).isEqualTo(Duration.ofMinutes(2));
        assertThat(p.displayTimeZone()).isEqualTo(ZoneId.of("Asia/Riyadh"));
    }

    private void assertStartupFails(String override, String message) {
        runner.withPropertyValues(VALID).withPropertyValues(override)
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause().hasMessageContaining(message));
    }
}
