package coral;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** CORAL: the web app and the background worker run in this one JVM. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class CoralApplication {

    public static void main(String[] args) throws IOException {
        // SQLite creates the database file but not its folder.
        Files.createDirectories(Path.of(System.getenv().getOrDefault("CORAL_DATA_DIR", "data")));
        SpringApplication.run(CoralApplication.class, args);
    }
}
