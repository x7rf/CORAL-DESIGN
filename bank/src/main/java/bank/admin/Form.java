package bank.admin;

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class Form {
    record Field(String name, String label, String type, String value, String error,
                 Map<String, String> options, boolean required) {}
    private final Map<String, String> values;
    private final Map<String, String> errors = new LinkedHashMap<>();
    private final List<Field> fields = new ArrayList<>();

    Form(Map<String, String> values) {
        this.values = values;
    }

    <T> T read(String key, Function<String, T> validate) {
        try {
            return validate.apply(values.get(key));
        } catch (IllegalArgumentException | DateTimeException error) {
            error(key, error.getMessage());
            return null;
        }
    }

    void error(String key, String message) {
        errors.put(key, message);
    }

    boolean valid() {
        return errors.isEmpty();
    }

    Form field(String key, String label, String type, boolean required) {
        fields.add(new Field(key, label, type, values.getOrDefault(key, ""), errors.get(key), Map.of(), required));
        return this;
    }

    Form select(String key, String label, Map<String, String> choices, String all) {
        var options = new LinkedHashMap<String, String>();
        if (all != null) options.put("", all);
        choices.entrySet().stream().sorted(Map.Entry.comparingByValue())
                .forEach(option -> options.put(option.getKey(), option.getValue()));
        fields.add(new Field(key, label, "select", values.getOrDefault(key, ""), errors.get(key), options, all == null));
        return this;
    }

    List<Field> fields() {
        return fields;
    }
}
