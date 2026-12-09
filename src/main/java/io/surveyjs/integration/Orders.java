package io.surveyjs.integration;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/**
 * The orders table as the Work with Records examples write it: the checked values of a write, the insert that returns
 * the stored order, and the update of the fields a client sent. Plumbing: examples/Records*Controller show what the
 * endpoints do.
 */
@Component
public class Orders {

    /** The fields a client may write, and their types. "id" is the key: the database assigns it. */
    public static final Map<String, String> WRITABLE = Map.of("customer", "string", "country", "string", "product", "string",
            "quantity", "integer", "amount", "number", "ordered_on", "date", "status", "string", "priority", "boolean");

    private static final Map<String, String> TYPE_NAMES = Map.of("string", "a text", "integer", "a whole number", "number", "a number",
            "date", "a date (YYYY-MM-DD)", "boolean", "true or false");

    private final JdbcClient jdbc;

    public Orders(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The fields of a new order: the defaults, then the body's fields, checked: 422 { error } for a body that isn't an
     * object, an unknown field or a value of the wrong type. An id in the body is ignored: the database assigns it.
     */
    public static Map<String, Object> newValues(String body, Map<String, Object> defaults) {
        Map<String, Object> values = new LinkedHashMap<>(defaults);
        values.putAll(values(body, false));
        return values;
    }

    /**
     * The fields of an update, checked as {@link #newValues} checks them. An id in the body is refused (it can't
     * change), and at least one field is needed: the list sends the changed ones.
     */
    public static Map<String, Object> changedValues(String body) {
        return values(body, true);
    }

    /** Today on the server, YYYY-MM-DD (UTC): a new order's default ordered_on. */
    public static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }

    /** Inserts checked values and returns the stored order, with its id and what the database filled in. */
    public Map<String, Object> insert(Map<String, Object> values) {
        KeyHolder id = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO orders (" + String.join(", ", values.keySet()) + ") VALUES ("
                        + values.keySet().stream().map(field -> ":" + field).collect(Collectors.joining(", ")) + ")")
                .params(values).update(id, "id");
        return jdbc.sql("SELECT * FROM orders WHERE id = ?").param(Objects.requireNonNull(id.getKey()).intValue()).query().singleRow();
    }

    /** Sets these fields, and only these, on the order with this id from the URL. Returns 0 when there's no such order. */
    public int update(String id, Map<String, Object> values) {
        String set = values.keySet().stream().map(field -> field + " = :" + field).collect(Collectors.joining(", "));
        return jdbc.sql("UPDATE orders SET " + set + " WHERE id = :id").params(values).param("id", id(id)).update();
    }

    /**
     * The order id from the URL: null for one that isn't a whole number the id column can hold, so "abc" is an unknown
     * order, not an error.
     */
    public static Integer id(String id) {
        if (!id.matches("[0-9]{1,18}")) {
            return null;
        }
        long number = Long.parseLong(id);
        return number <= Integer.MAX_VALUE ? (int) number : null;
    }

    private static Map<String, Object> values(String body, boolean update) {
        JsonNode order = StoredJson.jsonOrNull(body);
        if (order == null || !order.isObject()) {
            throw unprocessable("Expected an order: a JSON object");
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : order.properties()) {
            String field = entry.getKey();
            JsonNode value = entry.getValue();
            if (field.equals("id")) {
                if (update) {
                    throw unprocessable("The id can't be changed");
                }
                continue;
            }
            String type = WRITABLE.get(field);
            if (type == null) {
                throw unprocessable("Unknown field: " + field);
            }
            if (!value.isNull() && !isOfType(type, value)) {
                throw unprocessable(field + " must be " + TYPE_NAMES.get(type) + " or null");
            }
            values.put(field, type.equals("boolean") ? value.isBoolean() && value.asBoolean()   // a cleared check box is false
                    : value.isNull() ? null : value.isString() ? value.asString() : value.numberValue());
        }
        if (update && values.isEmpty()) {
            throw unprocessable("Expected the changed fields");
        }
        return values;
    }

    private static boolean isOfType(String type, JsonNode value) {
        return switch (type) {
            case "string" -> value.isString();
            case "integer" -> value.isIntegralNumber() && value.canConvertToLong();
            case "number" -> value.isNumber() && Double.isFinite(value.doubleValue());
            case "date" -> value.isString() && isDate(value.asString());
            default -> value.isBoolean();
        };
    }

    private static boolean isDate(String value) {
        if (!value.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return false;
        }
        try {
            LocalDate.parse(value);
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }

    private static ResponseStatusException unprocessable(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
