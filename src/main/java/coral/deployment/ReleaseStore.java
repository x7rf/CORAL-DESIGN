package coral.deployment;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.stereotype.Component;

import coral.sandbox.SandboxProperties;
import coral.worker.StageFailure;

/**
 * Runnable bank jars, kept by content: data/work/releases/&lt;sha256&gt;.jar. A file is only ever added whole and with
 * the expected checksum, so the jar CORAL deploys or restores is byte for byte the one it validated or saved.
 */
@Component
public class ReleaseStore {

    private final SandboxProperties properties;

    public ReleaseStore(SandboxProperties properties) {
        this.properties = properties;
    }

    public Path jar(String sha256) {
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("not a SHA-256: " + sha256);
        }
        return folder().resolve(sha256 + ".jar");
    }

    public boolean has(String sha256) {
        return Files.isRegularFile(jar(sha256));
    }

    /** Keeps a copy of {@code file}, which must have the given checksum. Returns the stored path. */
    public Path keep(Path file, String sha256) {
        Path target = jar(sha256);
        if (Files.isRegularFile(target) && sha256(target).equals(sha256)) {
            return target;
        }
        try {
            Files.createDirectories(folder());
            Path partial = folder().resolve(sha256 + "." + UUID.randomUUID().toString().substring(0, 8) + ".partial");
            Files.copy(file, partial, StandardCopyOption.REPLACE_EXISTING);
            String actual = sha256(partial);
            if (!actual.equals(sha256)) {
                Files.deleteIfExists(partial);
                throw new StageFailure("the jar's SHA-256 is " + actual + ", expected " + sha256);
            }
            readableByAll(partial);
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException e) {
            throw new StageFailure("could not keep the release jar: " + e.getMessage(), e);
        }
    }

    public Path folder() {
        return properties.workDir().resolve("releases");
    }

    public static String sha256(Path file) {
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
        } catch (IOException e) {
            throw new StageFailure("could not read " + file.getFileName() + ": " + e.getMessage(), e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The bank runs as another user, so a file copied into its container must be readable by everyone. */
    static void readableByAll(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system: permissions are not the issue there
        }
    }
}
