package coral.deployment;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.temporal.ChronoUnit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.convert.DurationUnit;

/**
 * Deployment and rollback settings, from the coral.deployment section of config/coral.yml (D-04, D-11, D-17).
 *
 * @param enabled      run the release loop (tests turn it off and drive it by hand)
 * @param versionUrl   the bank's /version; empty means the health URL with its path replaced by /version
 * @param bankLabel    the Docker label (key=value) that marks the bank's container
 * @param jarPath      where the runnable jar lives inside the bank's container
 * @param releasePath  where the release id file lives inside the bank's container
 * @param verifyChecks consecutive healthy checks that verify a rollback (D-04, default 3)
 * @param pollInterval how often the release loop looks at the deployment in progress
 * @param demoDir      folder for the one-shot demo flags fail-next-deploy and fail-next-restore (S7, S7b)
 */
@ConfigurationProperties("coral.deployment")
public record DeploymentProperties(Boolean enabled, URI versionUrl, String bankLabel, String jarPath, String releasePath,
                                   Integer verifyChecks, @DurationUnit(ChronoUnit.SECONDS) Duration pollInterval,
                                   Path demoDir) {

    public DeploymentProperties {
        enabled = enabled == null || enabled;
        bankLabel = bankLabel == null || bankLabel.isBlank() ? "coral.target=bank" : bankLabel;
        jarPath = jarPath == null || jarPath.isBlank() ? "/app/bank.jar" : jarPath;
        releasePath = releasePath == null || releasePath.isBlank() ? "/app/RELEASE" : releasePath;
        verifyChecks = verifyChecks == null ? 3 : verifyChecks;
        pollInterval = pollInterval == null ? Duration.ofSeconds(1) : pollInterval;
        demoDir = demoDir == null ? Path.of(System.getenv().getOrDefault("CORAL_DATA_DIR", "data"), "demo") : demoDir;
        if (verifyChecks < 1 || verifyChecks > 10) {
            throw new IllegalArgumentException("coral.deployment.verify-checks must be between 1 and 10 (was " + verifyChecks + ")");
        }
        if (pollInterval.isNegative() || pollInterval.isZero() || pollInterval.compareTo(Duration.ofSeconds(10)) > 0) {
            throw new IllegalArgumentException("coral.deployment.poll-interval must be between 1ms and 10s");
        }
    }

    /** The /version URL, from the setting or from the health URL. */
    public URI versionUrl(URI healthUrl) {
        return versionUrl != null ? versionUrl : healthUrl.resolve("/version");
    }
}
