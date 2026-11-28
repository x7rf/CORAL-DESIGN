package coral.deployment;

import java.nio.file.Path;
import java.util.Optional;

/**
 * The running Banking System, as CORAL's deployer sees it (D-11). {@link DockerBank} is the real one: it reads the
 * bank's /version and /health over HTTP and switches jars in the bank's container with the Docker command line.
 * Tests use a fake. Candidate code never reaches this: the validator has no network and no Docker access.
 */
public interface BankRuntime {

    /** What the bank's /version reports: its release id and the SHA-256 of the jar it runs. */
    record BankVersion(String version, String jarSha256) {
    }

    /** Reads /version now (never cached). Empty when the bank does not answer with a valid version. */
    Optional<BankVersion> version();

    /** One /health probe: true for 200 with {"status":"UP"}. */
    boolean healthy();

    /** Copies the jar the bank is running to {@code target}. Throws a StageFailure if it cannot. */
    void copyRunningJar(Path target);

    /**
     * Stops the bank and puts {@code jar} and its release id in place of the current ones. The bank's database is a
     * separate service and volume, so its data is untouched. The bank stays stopped until {@link #start()}.
     */
    void install(Path jar, String release);

    /** Starts the bank's container. Throws a StageFailure if Docker refuses. */
    void start();

    /** Why the bank is not running since the last start (it exited or keeps restarting), or empty. */
    Optional<String> stopped();
}
