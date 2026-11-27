package bank.admin;

import java.io.Console;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;

@SpringBootApplication
public class BankApplication {
    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("admin")) {
            createAdmin();
            return;
        }
        SpringApplication.run(BankApplication.class, args);
    }

    private static void createAdmin() {
        Console console = System.console();
        if (console == null) {
            throw new IllegalStateException("Run the admin command from an interactive terminal.");
        }
        String email = Input.email(console.readLine("Administrator email: "));
        char[] password = console.readPassword("Password (12 to 256 characters): ");
        char[] repeated = console.readPassword("Repeat password: ");
        try {
            if (password == null || password.length < 12 || password.length > 256
                    || new String(password).isBlank() || !Arrays.equals(password, repeated)) {
                throw new IllegalArgumentException("Use a matching password of 12 to 256 characters.");
            }
            try (var context = new SpringApplicationBuilder(BankApplication.class)
                    .web(WebApplicationType.NONE).run()) {
                context.getBean(Administrators.class).create(email, password);
            }
            console.printf("Administrator created for %s.%n", email);
        } finally {
            if (password != null) Arrays.fill(password, '\0');
            if (repeated != null) Arrays.fill(repeated, '\0');
        }
    }
}
