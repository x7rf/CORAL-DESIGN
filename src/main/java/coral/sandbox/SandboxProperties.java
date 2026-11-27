package coral.sandbox;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The isolated validator, from the coral.sandbox section of config/coral.yml (FR-09, D-14).
 *
 * @param image   the validator image Compose builds from validator/Dockerfile
 * @param source  the bank's source folder; each cycle is repaired against a snapshot of it (its revision)
 * @param workDir where CORAL keeps revision snapshots and short-lived job folders
 * @param memory  memory limit for one validator container (Docker syntax, such as 1536m)
 * @param cpus    CPU limit for one validator container
 * @param pids    process limit for one validator container
 * @param docker  the Docker command CORAL uses to start validator containers
 */
@ConfigurationProperties("coral.sandbox")
public record SandboxProperties(String image, Path source, Path workDir, String memory, String cpus, Integer pids,
                                String docker) {

    public SandboxProperties {
        image = blank(image) ? "coral-validator:local" : image;
        source = source == null ? Path.of("bank") : source;
        workDir = workDir == null ? Path.of(System.getenv().getOrDefault("CORAL_DATA_DIR", "data"), "work") : workDir;
        memory = blank(memory) ? "1536m" : memory;
        cpus = blank(cpus) ? "2" : cpus;
        pids = pids == null ? 512 : pids;
        docker = blank(docker) ? "docker" : docker;
        if (!memory.matches("[0-9]+[kmg]?") || !cpus.matches("[0-9]+(\\.[0-9]+)?") || pids < 64) {
            throw new IllegalArgumentException("coral.sandbox: memory like 1536m, cpus like 2, pids of at least 64");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
