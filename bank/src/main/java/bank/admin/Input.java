package bank.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class Input {
    static final BigDecimal MAX_AMOUNT = new BigDecimal("99999999999999.99");

    private Input() {}

    static String text(String value) {
        return value == null ? "" : value.strip();
    }

    static String require(String value, int length, String label) {
        value = text(value);
        if (value.isEmpty() || value.length() > length) {
            throw new IllegalArgumentException(label + " must contain 1 to " + length + " characters.");
        }
        return value;
    }

    static String email(String value) {
        value = require(value, 254, "Email");
        if (!value.matches("^[^@\\s.][^@\\s]*@[^@\\s.]+(?:\\.[^@\\s.]+)+$")) {
            throw new IllegalArgumentException("Enter a valid email address.");
        }
        return value;
    }

    static String name(String value) {
        value = require(value, 150, "Full name").replaceAll("(?U)\\s+", " ");
        if (value.codePoints().noneMatch(Character::isLetter)) {
            throw new IllegalArgumentException("Enter a name containing letters.");
        }
        return value;
    }

    static String phone(String value) {
        value = require(value, 32, "Phone number");
        String digits = value.replaceAll("[^0-9]", "");
        if (!value.matches("\\+?[0-9 ()-]+") || digits.length() < 7 || digits.length() > 15) {
            throw new IllegalArgumentException("Enter a phone number with 7 to 15 digits.");
        }
        return (value.startsWith("+") ? "+" : "") + digits;
    }

    static BigDecimal amount(String value, boolean allowZero) {
        value = text(value);
        if (value.length() > 40 || !value.matches("(?:[0-9]+(?:\\.[0-9]{0,2})?|\\.[0-9]{1,2})")) {
            throw new IllegalArgumentException("Enter a valid amount with at most two decimal places.");
        }
        BigDecimal amount = new BigDecimal(value).setScale(2, RoundingMode.UNNECESSARY);
        if (amount.compareTo(MAX_AMOUNT) > 0 || (!allowZero && amount.signum() == 0)) {
            throw new IllegalArgumentException("Enter " + (allowZero ? "zero or a positive amount." : "an amount greater than zero.")
                    + " The maximum is 99,999,999,999,999.99.");
        }
        return amount;
    }

    static String choice(String value, Map<String, String> options, String label) {
        if (value == null || !options.containsKey(value)) {
            throw new IllegalArgumentException("Choose a valid " + label + ".");
        }
        return value;
    }

    static UUID submission(String value) {
        try {
            UUID id = UUID.fromString(value == null ? "" : value);
            if (id.toString().equalsIgnoreCase(value)) return id;
        } catch (IllegalArgumentException ignored) {
            // Treat invalid form identifiers as expired forms.
        }
        throw new IllegalArgumentException("Open a new form and try again.");
    }

    /** A statement month in the form 2026-11. Anything else is treated as a page that does not exist. */
    static YearMonth month(String value) {
        if (value != null && value.matches("[0-9]{4}-[0-9]{2}")) {
            try {
                return YearMonth.parse(value);
            } catch (DateTimeException ignored) {
                // Fall through to 404, as for any other unknown page.
            }
        }
        throw notFound();
    }

    static String code(String prefix, int length) {
        return prefix + UUID.randomUUID().toString().replace("-", "")
                .substring(0, length).toUpperCase(Locale.ROOT);
    }

    static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
