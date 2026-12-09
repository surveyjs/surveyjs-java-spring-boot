package io.surveyjs.integration;

import java.math.BigInteger;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/**
 * A filter tree, {@code toFilterTree(request.filter)} in the browser, as an SQL condition with named parameters. The
 * tree's shape is survey-core's filter-tree.schema.json, and its meaning is the list's own filter, as survey-core/query
 * renders it for a Node server:
 * <ul>
 * <li>each condition is two-valued: a null field is never equal, greater or containing, and always "not" it;</li>
 * <li>text compares trimmed and case-insensitively, and contains is a substring with % and _ taken literally;</li>
 * <li>a value is coerced to its field's type ('10' is 10 for a number field).</li>
 * </ul>
 *
 * <p>{@code fields} is the allowlist, code and never request data: field name to {@link Field} (column, type), where
 * type is "string", "number", "date" (a "YYYY-MM-DD" text) or "boolean". Column names come from it only, and every
 * value of the tree reaches SQL as a named parameter (JdbcClient expands a list for IN). Used by records-query; when you
 * copy it, copy this class too.
 */
public final class FilterTree {

    /** An allowed field: its column and type. */
    public record Field(String column, String type) {
    }

    /** The condition for WHERE, and its named parameters. */
    public record Where(String sql, Map<String, Object> params) {
    }

    /** One condition after the field lookup and the coercion to the field's type. */
    private record Condition(Field field, String op, Object value) {
        List<?> values() {
            return (List<?>) value;
        }
    }

    static final Map<String, String> OPERATORS = Map.ofEntries(Map.entry("equal", "scalar"), Map.entry("notequal", "scalar"),
            Map.entry("greater", "scalar"), Map.entry("less", "scalar"), Map.entry("greaterorequal", "scalar"),
            Map.entry("lessorequal", "scalar"), Map.entry("contains", "scalar"), Map.entry("notcontains", "scalar"),
            Map.entry("anyof", "list"), Map.entry("noneof", "list"), Map.entry("allof", "list"), Map.entry("empty", "none"),
            Map.entry("notempty", "none"));

    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");
    private static final Pattern WHOLE = Pattern.compile("[+-]?\\d+");
    private static final Pattern DATE = Pattern.compile(
            "(\\d{4})-(\\d{2})-(\\d{2})(T([01]\\d|2[0-3]):[0-5]\\d(:[0-5]\\d(\\.\\d{1,3})?)?(Z|[+-]([01]\\d|2[0-3]):[0-5]\\d))?");

    private FilterTree() {
    }

    // #region sjs:records-query.filter
    // Translate the validated filter tree into an SQL condition with named parameters
    public static Where where(JsonNode tree, Map<String, Field> fields) {
        Map<String, Object> params = new LinkedHashMap<>();
        return new Where(tree == null ? "1 = 1" : node(tree, fields, params), params);
    }

    private static String node(JsonNode node, Map<String, Field> fields, Map<String, Object> params) {
        String kind = node.propertyNames().iterator().next();
        return switch (kind) {
            case "and", "or" -> node.get(kind).valueStream().map(item -> node(item, fields, params))
                    .collect(Collectors.joining(" " + kind.toUpperCase(Locale.ROOT) + " ", "(", ")"));
            case "not" -> "NOT " + node(node.get("not"), fields, params);
            case "const" -> node.get("const").asBoolean() ? "1 = 1" : "1 = 0";
            default -> prepare(node, fields).map(condition -> condition(condition, params)).orElse("1 = 0");
        };
    }

    private static String condition(Condition c, Map<String, Object> params) {
        String column = "\"" + c.field().column() + "\"";
        boolean text = c.field().type().equals("string");
        Function<Object, String> bind = value -> {
            String name = "p" + params.size();
            params.put(name, value);
            return ":" + name;
        };
        UnaryOperator<String> is = test -> "(" + column + " IS NOT NULL AND " + test + ")";
        // Include null values in negated comparisons to match filtering in the browser
        UnaryOperator<String> isNot = test -> "(" + column + " IS NULL OR NOT " + test + ")";
        String compared = text ? "LOWER(TRIM(" + column + "))" : column;
        Function<Object, Object> comparedValue = v -> text ? ((String) v).strip().toLowerCase(Locale.ROOT) : v;
        Function<Object, String> equal = v -> "(" + compared + " = " + bind.apply(comparedValue.apply(v)) + ")";
        Supplier<String> in = () -> "(" + compared + " IN (" + bind.apply(c.values().stream().map(comparedValue).toList()) + "))";
        String lower = text ? "LOWER(" + column + ")" : "LOWER(CAST(" + column + " AS VARCHAR))";
        Function<Object, String> like = t -> "(" + lower + " LIKE " + bind.apply(likePattern((String) t)) + " ESCAPE '!')";

        Object value = c.value();
        return switch (c.op()) {
            case "equal" -> is.apply(equal.apply(value));
            case "notequal" -> isNot.apply(equal.apply(value));
            case "greater" -> is.apply("(" + column + " > " + bind.apply(value) + ")");
            case "less" -> is.apply("(" + column + " < " + bind.apply(value) + ")");
            // Apply trimmed, case-insensitive text equality in inclusive comparisons
            case "greaterorequal" -> is.apply("(" + equal.apply(value) + " OR " + column + " > " + bind.apply(value) + ")");
            case "lessorequal" -> is.apply("(" + equal.apply(value) + " OR " + column + " < " + bind.apply(value) + ")");
            case "contains" -> is.apply(like.apply(value));
            case "notcontains" -> isNot.apply(like.apply(value));
            case "allof" -> is.apply(c.values().stream().map(like).collect(Collectors.joining(" AND ", "(", ")")));
            case "anyof" -> is.apply(in.get());
            case "noneof" -> isNot.apply(in.get());
            case "empty" -> "(" + column + " IS NULL" + (text ? " OR " + column + " = ''" : "") + ")";
            default -> "(" + column + " IS NOT NULL" + (text ? " AND " + column + " <> ''" : "") + ")";
        };
    }
    // #endregion

    /** True when node has the shape filter-tree.schema.json describes. */
    public static boolean isValid(JsonNode node) {
        if (node == null || !node.isObject() || node.isEmpty()) {
            return false;
        }
        Set<String> keys = Set.copyOf(node.propertyNames());
        for (String kind : List.of("and", "or")) {
            if (keys.contains(kind)) {
                JsonNode items = node.get(kind);
                return keys.size() == 1 && items.isArray() && items.size() >= 2 && items.valueStream().allMatch(FilterTree::isValid);
            }
        }
        if (keys.contains("not")) {
            return keys.size() == 1 && isValid(node.get("not"));
        }
        if (keys.contains("const")) {
            return keys.size() == 1 && node.get("const").isBoolean();
        }
        if (!Set.of("field", "op", "value").containsAll(keys) || !node.path("field").isString() || node.get("field").asString().isEmpty()
                || !node.path("op").isString() || !OPERATORS.containsKey(node.get("op").asString())) {
            return false;
        }
        JsonNode value = node.get("value");
        return switch (OPERATORS.get(node.get("op").asString())) {
            case "none" -> value == null;
            case "scalar" -> value != null && isScalar(value);
            default -> value != null && value.isArray() && !value.isEmpty() && value.valueStream().allMatch(FilterTree::isScalar);
        };
    }

    /**
     * The read request's sort, as the list sorts on its own: empty values last in both directions, and text by its lower
     * case ("" counts as empty). field is the allowlist's {@link Field}.
     */
    public static String orderBy(Field field, String direction) {
        String column = "\"" + field.column() + "\"";
        String sorted = field.type().equals("string") ? "LOWER(NULLIF(" + column + ", ''))" : column;
        return sorted + (direction.equals("desc") ? " DESC" : " ASC") + " NULLS LAST";
    }

    /**
     * One condition after the field lookup and the coercion to the field's type, or empty where the list matches no
     * record whatever the field holds ("contains ''"), as survey-core/query folds it. "= ''" is "empty", as
     * toFilterTree writes it.
     */
    private static Optional<Condition> prepare(JsonNode node, Map<String, Field> fields) {
        String name = node.get("field").asString();
        Field field = fields.get(name);
        if (field == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown field: " + name);
        }
        String op = node.get("op").asString();
        JsonNode value = node.get("value");
        boolean emptyText = value != null && value.isString() && value.asString().isEmpty();
        return Optional.ofNullable(switch (op) {
            case "empty", "notempty" -> new Condition(field, op, null);
            case "equal", "notequal" -> emptyText ? new Condition(field, op.equals("equal") ? "empty" : "notempty", null)
                    : new Condition(field, op, coerce(field.type(), value));
            // the list: contains of "" or a falsy value is false for every record, and so is notcontains ""
            case "contains", "notcontains" -> emptyText || (op.equals("contains") && isFalsy(value)) ? null
                    : new Condition(field, op, asText(value));
            // on a text: every item is a substring; a falsy item matches nothing
            case "allof" -> value.valueStream().anyMatch(FilterTree::isFalsy) ? null
                    : new Condition(field, op, value.valueStream().map(FilterTree::asText).toList());
            case "anyof", "noneof" -> new Condition(field, op, value.valueStream().map(item -> coerce(field.type(), item)).toList());
            default -> new Condition(field, op, coerce(field.type(), value));
        });
    }

    /** A value of the tree as its field's type: the tree keeps what the expression typed ('10' is a text). */
    private static Object coerce(String type, JsonNode value) {
        String text = value.isString() ? value.asString() : null;
        switch (type) {
            case "number" -> {
                if (value.isNumber()) {
                    return value.numberValue();
                }
                if (text != null && NUMBER.matcher(text.strip()).matches()) {
                    return WHOLE.matcher(text.strip()).matches() ? new BigInteger(text.strip()) : Double.parseDouble(text.strip());
                }
            }
            case "boolean" -> {
                if (value.isBoolean()) {
                    return value.asBoolean();
                }
                if (text != null && (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false"))) {
                    return text.equalsIgnoreCase("true");
                }
            }
            case "date" -> {
                if (text != null && isDate(text)) {
                    return text;
                }
            }
            case "string" -> {
                return asText(value);
            }
            default -> {
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The filter is not valid");
    }

    /** '%text%' in lower case, with LIKE's own characters escaped by "!" (ESCAPE '!'). */
    private static String likePattern(String text) {
        return "%" + text.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    /** A scalar as JavaScript's String() writes it, which is what the list compares a text with. */
    private static String asText(JsonNode value) {
        if (value.isFloatingPointNumber()) {
            double number = value.doubleValue();
            return number == Math.rint(number) && Math.abs(number) < 1e15 ? Long.toString((long) number) : value.asString();
        }
        return value.asString();
    }

    /** Falsy as the list's JavaScript sees it: "", 0 or false. */
    private static boolean isFalsy(JsonNode value) {
        return value.isString() ? value.asString().isEmpty() : value.isBoolean() ? !value.asBoolean() : value.isNumber() && value.doubleValue() == 0;
    }

    private static boolean isScalar(JsonNode value) {
        return value.isString() || value.isBoolean() || (value.isNumber() && Double.isFinite(value.doubleValue()));
    }

    /** "YYYY-MM-DD" for a calendar date, or ISO 8601 with an offset for a moment, as toFilterTree writes dates. */
    private static boolean isDate(String value) {
        Matcher date = DATE.matcher(value);
        if (!date.matches()) {
            return false;
        }
        try {
            LocalDate.of(Integer.parseInt(date.group(1)), Integer.parseInt(date.group(2)), Integer.parseInt(date.group(3)));
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }
}
