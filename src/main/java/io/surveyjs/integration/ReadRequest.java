package io.surveyjs.integration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.surveyjs.integration.FilterTree.Field;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/**
 * The validated read request for server-side pagination: { skip, take, filter, sort }. The client sends
 * IDataSourceReadRequest with filter = toFilterTree(request.filter). Anything else answers 400 { error }. The checks are
 * plumbing; examples/RecordsQueryController shows what the endpoint does with the result.
 *
 * @param filter the checked filter tree, or null for no filter
 * @param sort   the fields to sort by, the key last
 */
public record ReadRequest(long skip, int take, JsonNode filter, List<Sort> sort) {

    public static final int MAX_TAKE = 100;

    /** One sort item: a field of the allowlist, and "asc" or "desc". */
    public record Sort(String field, String direction) {
    }

    /**
     * The request body, checked. fields is the allowlist (field name to {@link Field}). The sort ends with key, unless
     * the request already sorts by it: records with equal values keep one order from page to page.
     */
    public static ReadRequest parse(String body, Map<String, Field> fields, String key) {
        JsonNode read = exactKeys(StoredJson.jsonOrNull(body), "skip", "take", "filter", "sort");
        if (!read.get("sort").isArray()) {
            throw badRequest("Expected { skip, take, filter, sort }");
        }
        JsonNode skip = read.get("skip");
        JsonNode take = read.get("take");
        if (!isWhole(skip) || skip.longValue() < 0 || !isWhole(take) || take.longValue() < 1 || take.longValue() > MAX_TAKE) {
            throw badRequest("skip must be 0 or more and take 1 to " + MAX_TAKE);
        }

        Map<String, Sort> sort = new LinkedHashMap<>();
        for (JsonNode item : read.get("sort")) {
            JsonNode direction = item.path("direction");   // missing or null: asc
            if (!item.isObject() || !Set.of("field", "direction").containsAll(item.propertyNames()) || !item.path("field").isString()
                    || !(direction.isMissingNode() || direction.isNull() || direction.asString("").matches("asc|desc"))) {
                throw badRequest("Expected { skip, take, filter, sort }");
            }
            String field = item.get("field").asString();
            if (!fields.containsKey(field)) {
                throw badRequest("Unknown field: " + field);
            }
            sort.putIfAbsent(field, new Sort(field, direction.isString() ? direction.asString() : "asc"));   // a field sorted twice keeps its first place
        }
        sort.putIfAbsent(key, new Sort(key, "asc"));

        return new ReadRequest(skip.longValue(), take.intValue(), filter(read.get("filter")), List.copyOf(sort.values()));
    }

    /** The body of the optional count: { filter } to the checked tree, or null for no filter. */
    public static JsonNode filterFrom(String body) {
        return filter(exactKeys(StoredJson.jsonOrNull(body), "filter").get("filter"));
    }

    /** The JSON body as an object with exactly these keys. */
    private static JsonNode exactKeys(JsonNode body, String... keys) {
        if (body == null || !body.isObject() || !Set.copyOf(body.propertyNames()).equals(Set.of(keys))) {
            throw badRequest("Expected { " + String.join(", ", keys) + " }");
        }
        return body;
    }

    private static JsonNode filter(JsonNode tree) {
        if (tree.isNull()) {
            return null;
        }
        if (!FilterTree.isValid(tree)) {
            throw badRequest("The filter is not valid");
        }
        return tree;
    }

    /** A whole number in JSON: 10, not 10.0, "10" or true. */
    private static boolean isWhole(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
