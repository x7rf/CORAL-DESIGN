package coral.config;

import java.time.Clock;

import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AppConfig {

    /** One clock for every timestamp, so tests can control time. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** FR-29: print the settings CORAL is running with, after they passed validation. */
    @Bean
    ApplicationRunner logSettings(CoralProperties p) {
        return args -> LoggerFactory.getLogger(CoralProperties.class).info(
                "Settings: health-check-interval={}, attempt-limit={}, stage-time-limit={}, observation-period={}",
                CoralProperties.human(p.healthCheckInterval()), p.attemptLimit(),
                CoralProperties.human(p.stageTimeLimit()), CoralProperties.human(p.observationPeriod()));
    }
}
