package coral.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import coral.worker.RepairWorker;

/** Runs the background worker every health-check interval. Tests turn it off with coral.worker.enabled=false. */
@Configuration
@ConditionalOnProperty(name = "coral.worker.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig implements SchedulingConfigurer {

    private final RepairWorker worker;
    private final CoralProperties properties;

    public SchedulingConfig(RepairWorker worker, CoralProperties properties) {
        this.worker = worker;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(worker::tick, properties.healthCheckInterval());
    }
}
