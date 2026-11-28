package bank.admin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public release identity for CORAL (D-11): {"version": release id, "jarSha256": SHA-256 of the running jar}.
 * The release id is written into the image when it is built (release-id.sh) and replaced by CORAL when it deploys a
 * validated release. Both are read once at startup: the bank is stopped whenever its jar is switched.
 */
@RestController
class Version {
    static final String UNKNOWN = "unknown";

    private final Map<String, String> body;

    Version(@Value("${bank.release-file:/app/RELEASE}") String releaseFile, @Value("${bank.jar-file:/app/bank.jar}") String jarFile) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("version", release(Path.of(releaseFile)));
        values.put("jarSha256", sha256(Path.of(jarFile)));
        this.body = values;
    }

    @GetMapping(value = "/version", produces = MediaType.APPLICATION_JSON_VALUE)
    Map<String, String> version() {
        return body;
    }

    static String release(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8).strip();
            return text.matches("src-[0-9a-f]{12}") ? text : UNKNOWN;
        } catch (IOException e) {
            return UNKNOWN;
        }
    }

    static String sha256(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
        } catch (IOException e) {
            return null;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
