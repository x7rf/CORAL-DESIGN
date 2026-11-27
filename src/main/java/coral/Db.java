package coral;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;

/** Small helpers for reading SQLite rows (times are stored as ISO-8601 UTC text). */
public final class Db {

    private Db() {
    }

    public static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    public static Instant instant(ResultSet rs, String column) throws SQLException {
        String text = rs.getString(column);
        return text == null ? null : Instant.parse(text);
    }
}
