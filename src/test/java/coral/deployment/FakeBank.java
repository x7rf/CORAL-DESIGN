package coral.deployment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import coral.sandbox.TargetSource;
import coral.worker.StageFailure;

/**
 * Stands in for the bank's container: a running release with its jar, health, and the install/start steps the
 * deployer uses. Starting makes the installed release run, unless a start failure or a crash is scripted.
 */
public class FakeBank implements BankRuntime {

    /** One install: the release id and the checksum of the jar put in place. */
    public record Install(String release, String jarSha256) {
    }

    private String version;
    private byte[] jar;
    private boolean up = true;
    private boolean healthy = true;
    private String installedRelease;
    private byte[] installedJar;
    public boolean failNextStart;
    public boolean startsAsOtherVersion;
    public String crash;
    public final List<Install> installs = new ArrayList<>();
    public int starts;

    /** A bank running the release built from the source folder, with a stand-in for the image's jar. */
    public static FakeBank runningSourceFolder(Path source) {
        FakeBank bank = new FakeBank();
        bank.version = TargetSource.revisionOf(source);
        bank.jar = ("image jar for " + bank.version).getBytes(StandardCharsets.UTF_8);
        return bank;
    }

    public synchronized void reset(Path source) {
        version = TargetSource.revisionOf(source);
        jar = ("image jar for " + version).getBytes(StandardCharsets.UTF_8);
        up = true;
        healthy = true;
        failNextStart = false;
        startsAsOtherVersion = false;
        crash = null;
        installs.clear();
        starts = 0;
    }

    public synchronized void setHealthy(boolean healthy) {
        this.healthy = healthy;
    }

    public synchronized void setUp(boolean up) {
        this.up = up;
    }

    public synchronized String runningVersion() {
        return up ? version : null;
    }

    public synchronized String runningJarSha() {
        return sha(jar);
    }

    @Override
    public synchronized Optional<BankVersion> version() {
        return up ? Optional.of(new BankVersion(version, sha(jar))) : Optional.empty();
    }

    @Override
    public synchronized boolean healthy() {
        return up && healthy;
    }

    @Override
    public synchronized void copyRunningJar(Path target) {
        try {
            Files.write(target, jar);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public synchronized void install(Path jarFile, String release) {
        try {
            installedJar = Files.readAllBytes(jarFile);
        } catch (IOException e) {
            throw new StageFailure("cannot read " + jarFile);
        }
        installedRelease = release;
        installs.add(new Install(release, sha(installedJar)));
        up = false;
    }

    @Override
    public synchronized void start() {
        starts++;
        if (failNextStart) {
            failNextStart = false;
            throw new StageFailure("docker start failed (scripted)");
        }
        version = startsAsOtherVersion ? "src-ffffffffffff" : installedRelease;
        jar = installedJar;
        up = crash == null;
    }

    @Override
    public synchronized Optional<String> stopped() {
        return Optional.ofNullable(crash);
    }

    private static String sha(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
