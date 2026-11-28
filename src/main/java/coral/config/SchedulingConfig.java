package coral.config;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

import coral.detection.HealthMonitor;
import coral.detection.LogCollector;
import coral.detection.TargetProperties;
import coral.worker.RepairWorker;

/**
 * The five background loops, each with its own thread so a long repair job never delays a health check, log
 * collection, an observation verdict or a rollback:
 * <ul>
 *   <li>health checks, starting every health-check interval (FR-02);</li>
 *   <li>log collection, every log-poll interval, which is at most one health-check interval (FR-01, NFR-02);</li>
 *   <li>the repair worker, every health-check interval;</li>
 *   <li>the release manager (deploy, observe, roll back), every deployment poll interval;</li>
 *   <li>alert email delivery, every few seconds (FR-26).</li>
 * </ul>
 * Tests turn loops off with coral.worker.enabled=false and coral.target.enabled=false.
 */
@Configuration
public class SchedulingConfig implements SchedulingConfigurer {

    static final int LOOPS = 5;
    static final java.time.Duration MAIL_INTERVAL = java.time.Duration.ofSeconds(3);

    private final RepairWorker worker;
    private final HealthMonitor health;
    private final LogCollector logs;
    private final CoralProperties properties;
    private final TargetProperties target;
    private final boolean workerEnabled;
    private final ThreadPoolTaskScheduler scheduler;
    private final coral.deployment.ReleaseManager releases;
    private final coral.deployment.DeploymentProperties deployment;
    private final coral.notification.MailDelivery mail;

    public SchedulingConfig(RepairWorker worker, HealthMonitor health, LogCollector logs, CoralProperties properties,
                            TargetProperties target, @Value("${coral.worker.enabled:true}") boolean workerEnabled,
                            ThreadPoolTaskScheduler coralScheduler, coral.deployment.ReleaseManager releases,
                            coral.deployment.DeploymentProperties deployment, coral.notification.MailDelivery mail) {
        this.worker = worker;
        this.health = health;
        this.logs = logs;
        this.properties = properties;
        this.target = target;
        this.workerEnabled = workerEnabled;
        this.scheduler = coralScheduler;
        this.releases = releases;
        this.deployment = deployment;
        this.mail = mail;
        if (target.logPollInterval().compareTo(properties.healthCheckInterval()) > 0) {
            throw new IllegalArgumentException("coral.target.log-poll-interval must not be longer than "
                    + "coral.health-check-interval, so a fault is detected within one interval (NFR-02)");
        }
    }

    /** One thread per loop. Spring shuts it down with the application. */
    @Bean
    static ThreadPoolTaskScheduler coralScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(LOOPS);
        scheduler.setThreadNamePrefix("coral-loop-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        return scheduler;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(scheduler);
        if (target.enabled()) {
            // Fixed rate: a check starts every interval, even when the previous one waited for its timeout.
            registrar.addFixedRateTask(health::check, properties.healthCheckInterval());
            registrar.addFixedDelayTask(logs::poll, target.logPollInterval());
            LoggerFactory.getLogger(SchedulingConfig.class).info(
                    "Watching the target: health {} every {} (timeout {} ms), log {} every {} ms",
                    target.healthUrl(), CoralProperties.human(properties.healthCheckInterval()),
                    target.healthTimeout().toMillis(), target.logFile(), target.logPollInterval().toMillis());
        }
        if (workerEnabled) {
            registrar.addFixedDelayTask(worker::tick, properties.healthCheckInterval());
            registrar.addFixedDelayTask(mail::deliverPending, MAIL_INTERVAL);
            if (deployment.enabled()) {
                registrar.addFixedDelayTask(releases::tick, deployment.pollInterval());
            }
        }
    }
}
