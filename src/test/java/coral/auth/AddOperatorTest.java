package coral.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import coral.TestDatabase;
import coral.notification.OperatorEmails;

/** scripts/add-operator.sh: a second operator, added beside a running CORAL, signs in like the first. */
@SpringBootTest(properties = {"coral.worker.enabled=false", "coral.target.enabled=false"})
class AddOperatorTest {

    private static final String DB = TestDatabase.freshUrl("add-operator");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB);
    }

    @Autowired OperatorRepository operators;
    @Autowired OperatorEmails emails;
    @Autowired JdbcClient jdbc;

    @Test
    void addsAHashedOperatorWithAnAlertAddress() {
        Path file = Path.of(DB.substring("jdbc:sqlite:".length()));
        String name = AddOperator.add(file, "Second.Reviewer", "a long enough password", "second@example.test");
        assertThat(name).isEqualTo("second.reviewer");
        Operator stored = operators.findByUsername("second.reviewer").orElseThrow();
        assertThat(stored.passwordHash()).startsWith("$2").doesNotContain("a long enough password");
        assertThat(emails.all()).extracting(OperatorEmails.Address::email).contains("second@example.test");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'OPERATOR_CREATED' AND detail = 'second.reviewer'")
                .query(Integer.class).single()).isEqualTo(1);

        assertThatThrownBy(() -> AddOperator.add(file, "second.reviewer", "a long enough password", ""))
                .hasMessageContaining("already exists");
        assertThatThrownBy(() -> AddOperator.add(file, "third", "short", "")).hasMessageContaining("at least");
        assertThatThrownBy(() -> AddOperator.add(file, "third", "a long enough password", "not-an-address"))
                .hasMessageContaining("not an email address");
        assertThat(operators.exists("third")).isFalse();
    }
}
