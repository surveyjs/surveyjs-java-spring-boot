package io.surveyjs;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;

import javax.sql.DataSource;

import io.surveyjs.storage.Seeder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Work with Records: GET /api/orders, POST /api/orders/query and /count, the writes of records-edit, and (demo only)
 * X-Demo-Fail and Start over. The reference's RecordsTest.
 *
 * <p>Every test starts from the seeded orders, with the identity restarted at 241: the next new id is 241.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class RecordsTest extends TestSupport {

    static final String READ = "{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": []}";
    static final String SHAPE = "Expected { skip, take, filter, sort }";
    static final String RANGE = "skip must be 0 or more and take 1 to 100";
    static final String FILTER = "The filter is not valid";

    static final List<JsonNode> SEEDED = seeded();

    @Autowired
    MockMvc mvc;

    @Autowired
    Seeder seeder;

    @Autowired
    DataSource dataSource;

    @Autowired
    JdbcClient jdbc;

    static List<JsonNode> seeded() {
        try {
            return StreamSupport.stream(JSON.readTree(Files.readString(Path.of("shared", "seed", "orders.json"))).spliterator(), false).toList();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @BeforeEach
    void seededOrders() {
        seeder.seedOrders(dataSource);
        jdbc.sql("ALTER TABLE orders ALTER COLUMN id RESTART WITH 241").update();
    }

    /** A JSON value with every number as its decimal value: 649 and 649.0 are the same amount. */
    static JsonNode canonical(JsonNode node) {
        if (node.isNumber()) {
            return JsonNodeFactory.instance.numberNode(node.decimalValue().stripTrailingZeros());
        }
        if (node.isArray()) {
            ArrayNode array = JSON.createArrayNode();
            node.forEach(item -> array.add(canonical(item)));
            return array;
        }
        if (node.isObject()) {
            ObjectNode object = JSON.createObjectNode();
            node.properties().forEach(entry -> object.set(entry.getKey(), canonical(entry.getValue())));
            return object;
        }
        return node;
    }

    static JsonNode seededArray() {
        ArrayNode array = JSON.createArrayNode();
        SEEDED.forEach(array::add);
        return array;
    }

    static ObjectNode seededOrder(int id) {
        return (ObjectNode) SEEDED.get(id - 1).deepCopy();
    }

    static List<Integer> ids(Predicate<JsonNode> filter) {
        return SEEDED.stream().filter(filter).map(order -> order.get("id").asInt()).toList();
    }

    static String text(JsonNode order, String field) {
        return order.path(field).isString() ? order.get(field).asString() : null;
    }

    MvcResult perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn();
    }

    MvcResult send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return perform(request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    JsonNode orders() throws Exception {
        return json(perform(get("/api/orders")));
    }

    JsonNode byId(int id) throws Exception {
        for (JsonNode order : orders()) {
            if (order.get("id").asInt() == id) {
                return order;
            }
        }
        return null;
    }

    void assertOrders(JsonNode expected) throws Exception {
        assertThat(canonical(orders())).isEqualTo(canonical(expected));
    }

    MvcResult query(String body) throws Exception {
        return send(post("/api/orders/query"), body);
    }

    static String read(String filter, String sort) {
        return "{\"skip\": 0, \"take\": 100, \"filter\": " + filter + ", \"sort\": " + sort + "}";
    }

    List<Integer> queryIds(String filter) throws Exception {
        return queryIds(filter, "[]");
    }

    List<Integer> queryIds(String filter, String sort) throws Exception {
        MvcResult r = query(read(filter, sort));
        assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
        JsonNode page = json(r);
        assertThat(page.get("total").asInt()).isLessThanOrEqualTo(100);
        return page.get("records").valueStream().map(order -> order.get("id").asInt()).toList();
    }

    // records-load

    @Test
    void getReturnsEveryOrderInKeyOrderAsSeeded() throws Exception {
        MvcResult r = perform(get("/api/orders"));
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(canonical(json(r))).isEqualTo(canonical(seededArray()));   // the same values: priority is true or false
        assertThat(json(r).size()).isEqualTo(240);
    }

    // records-query

    @Test
    void queryReturnsOnePageAndTheTotal() throws Exception {
        JsonNode page = json(query("{\"skip\": 10, \"take\": 10, \"filter\": null, \"sort\": []}"));
        assertThat(page.get("total").asInt()).isEqualTo(240);
        assertThat(page.get("records").valueStream().map(order -> order.get("id").asInt()).toList())
                .containsExactly(11, 12, 13, 14, 15, 16, 17, 18, 19, 20);
        assertThat(canonical(page.get("records").get(0))).isEqualTo(canonical(SEEDED.get(10)));
    }

    @Test
    void queryFiltersWithATreeAndSortsWithTheKeyLast() throws Exception {
        String tree = "{\"and\": [{\"field\": \"country\", \"op\": \"equal\", \"value\": \"germany\"},"
                + " {\"field\": \"priority\", \"op\": \"equal\", \"value\": true}]}";
        List<Integer> expected = SEEDED.stream().filter(o -> "Germany".equals(text(o, "country")) && o.get("priority").asBoolean())
                .sorted(Comparator.comparingDouble((JsonNode o) -> -o.get("amount").asDouble()).thenComparingInt(o -> o.get("id").asInt()))
                .map(o -> o.get("id").asInt()).toList();
        assertThat(expected).isNotEmpty();
        JsonNode page = json(query(read(tree, "[{\"field\": \"amount\", \"direction\": \"desc\"}]")));
        assertThat(page.get("records").valueStream().map(order -> order.get("id").asInt()).toList()).isEqualTo(expected);
        assertThat(page.get("total").asInt()).isEqualTo(expected.size());
    }

    @Test
    void aQuoteInAValueIsAValue() throws Exception {
        JsonNode page = json(query(read("{\"field\": \"customer\", \"op\": \"contains\", \"value\": \"O'Brien\"}", "[]")));
        long expected = SEEDED.stream().filter(o -> "Liam O'Brien".equals(text(o, "customer"))).count();
        assertThat(expected).isPositive();
        assertThat(page.get("total").asLong()).isEqualTo(expected);
        assertThat(page.get("records").valueStream().map(order -> order.get("customer").asString()).distinct().toList())
                .containsExactly("Liam O'Brien");
    }

    @Test
    void negationsKeepTheRowsWhoseFieldIsNull() throws Exception {
        List<Integer> nulls = ids(o -> o.get("status").isNull());
        assertThat(nulls).isNotEmpty();
        List<Integer> expected = ids(o -> !"new".equals(text(o, "status")));
        for (String tree : List.of("{\"field\": \"status\", \"op\": \"notequal\", \"value\": \"new\"}",
                "{\"not\": {\"field\": \"status\", \"op\": \"equal\", \"value\": \"new\"}}")) {
            List<Integer> found = new ArrayList<>();
            for (int skip : new int[] {0, 100, 200}) {
                json(query("{\"skip\": " + skip + ", \"take\": 100, \"filter\": " + tree + ", \"sort\": []}")).get("records")
                        .forEach(order -> found.add(order.get("id").asInt()));
            }
            assertThat(found).as(tree).isEqualTo(expected);
            assertThat(found).containsAll(nulls);
        }
        assertThat(queryIds("{\"not\": {\"field\": \"status\", \"op\": \"notequal\", \"value\": \"new\"}}"))
                .isEqualTo(ids(o -> "new".equals(text(o, "status"))).stream().limit(100).toList());
    }

    @Test
    void aValueIsCoercedToItsFieldsType() throws Exception {
        List<Integer> eleven = queryIds("{\"field\": \"quantity\", \"op\": \"equal\", \"value\": 11}");
        assertThat(eleven).isNotEmpty();
        assertThat(queryIds("{\"field\": \"quantity\", \"op\": \"equal\", \"value\": \" 11 \"}")).isEqualTo(eleven);
        assertThat(queryIds("{\"field\": \"quantity\", \"op\": \"equal\", \"value\": 10.5}")).isEmpty();   // not 10: no rounding
        List<Integer> urgent = ids(o -> o.get("priority").asBoolean());
        assertThat(urgent).isNotEmpty();
        assertThat(queryIds("{\"field\": \"priority\", \"op\": \"equal\", \"value\": \"TRUE\"}")).isEqualTo(urgent);
        assertError(query(read("{\"field\": \"priority\", \"op\": \"equal\", \"value\": \"yes\"}", "[]")), 400, FILTER);
        assertError(query(read("{\"field\": \"ordered_on\", \"op\": \"less\", \"value\": \"2026-02-30\"}", "[]")), 400, FILTER);
    }

    @Test
    void percentAndUnderscoreAreTakenLiterally() throws Exception {
        for (String text : List.of("100%", "_")) {
            List<Integer> expected = ids(o -> text(o, "product") != null && text(o, "product").toLowerCase().contains(text));
            assertThat(expected).as(text).isNotEmpty();
            assertThat(queryIds("{\"field\": \"product\", \"op\": \"contains\", \"value\": \"" + text + "\"}")).isEqualTo(expected);
        }
    }

    @Test
    void textComparesTrimmedAndInLowerCaseUnicodeIncluded() throws Exception {
        List<Integer> expected = ids(o -> text(o, "country") != null && text(o, "country").strip().equalsIgnoreCase("germany"));
        assertThat(queryIds("{\"field\": \"country\", \"op\": \"equal\", \"value\": \"  GERMANY \"}")).isEqualTo(expected);
        List<Integer> accented = ids(o -> text(o, "customer") != null && text(o, "customer").toLowerCase().contains("é"));
        assertThat(accented).isNotEmpty();
        assertThat(queryIds("{\"field\": \"customer\", \"op\": \"contains\", \"value\": \"É\"}")).isEqualTo(accented);   // H2's LOWER folds É
    }

    @Test
    void emptyValuesSortLastInBothDirections() throws Exception {
        List<Integer> empty = ids(o -> text(o, "status") == null || text(o, "status").isEmpty());
        assertThat(empty).isNotEmpty();
        for (String direction : List.of("asc", "desc")) {
            JsonNode page = json(query("{\"skip\": " + (240 - empty.size()) + ", \"take\": 100, \"filter\": null,"
                    + " \"sort\": [{\"field\": \"status\", \"direction\": \"" + direction + "\"}]}"));
            assertThat(page.get("records").valueStream().map(order -> order.get("id").asInt()).toList())
                    .as(direction).containsExactlyInAnyOrderElementsOf(empty);
        }
    }

    @Test
    void countReturnsTheTotalAFilterMatches() throws Exception {
        long expected = SEEDED.stream().filter(o -> o.get("status").isNull()).count();
        assertThat(json(send(post("/api/orders/count"), "{\"filter\": {\"field\": \"status\", \"op\": \"empty\"}}")).get("total").asLong())
                .isEqualTo(expected);
        assertThat(body(send(post("/api/orders/count"), "{\"filter\": null}"))).isEqualTo("{\"total\":240}");
    }

    @Test
    void queryRefusesABodyItDoesNotExpect() throws Exception {
        String[][] cases = {
            {"not an object", "[1, 2]", SHAPE},
            {"a missing key", "{\"skip\": 0, \"take\": 10, \"filter\": null}", SHAPE},
            {"an extra key", "{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": [], \"search\": \"x\"}", SHAPE},
            {"sort is not a list", "{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": \"amount\"}", SHAPE},
            {"a sort item without a field", "{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": [{\"direction\": \"asc\"}]}", SHAPE},
            {"a sort direction", "{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": [{\"field\": \"amount\", \"direction\": \"up\"}]}", SHAPE},
            {"skip below 0", "{\"skip\": -1, \"take\": 10, \"filter\": null, \"sort\": []}", RANGE},
            {"take 0", "{\"skip\": 0, \"take\": 0, \"filter\": null, \"sort\": []}", RANGE},
            {"take over 100", "{\"skip\": 0, \"take\": 101, \"filter\": null, \"sort\": []}", RANGE},
            {"take as text", "{\"skip\": 0, \"take\": \"10\", \"filter\": null, \"sort\": []}", RANGE},
            {"take as a boolean", "{\"skip\": 0, \"take\": true, \"filter\": null, \"sort\": []}", RANGE},
            {"take as a fraction", "{\"skip\": 0, \"take\": 10.0, \"filter\": null, \"sort\": []}", RANGE},
            {"an unknown operator", read("{\"field\": \"amount\", \"op\": \"like\", \"value\": 1}", "[]"), FILTER},
            {"expression text", read("\"{amount} > 1\"", "[]"), FILTER},
            {"a value of the wrong type", read("{\"field\": \"amount\", \"op\": \"greater\", \"value\": \"a lot\"}", "[]"), FILTER},
            {"a group of one", read("{\"and\": [{\"const\": true}]}", "[]"), FILTER},
            {"an unknown filter field", read("{\"field\": \"secret\", \"op\": \"equal\", \"value\": 1}", "[]"), "Unknown field: secret"},
            {"an unknown sort field", read("null", "[{\"field\": \"secret\"}]"), "Unknown field: secret"},
        };
        for (String[] c : cases) {
            MvcResult r = query(c[1]);
            assertThat(r.getResponse().getStatus()).as(c[0]).isEqualTo(400);
            assertError(r, 400, c[2]);
        }
    }

    @Test
    void aBodyThatIsNotJsonGetsTheEndpointsOwnError() throws Exception {
        // As the reference's json_decode: not the app's usual "The request body is not valid JSON"
        assertError(send(post("/api/orders/query"), "skip=0"), 400, SHAPE);
        assertError(send(post("/api/orders/count"), "skip=0"), 400, "Expected { filter }");
        assertError(send(post("/api/orders"), "skip=0"), 422, "Expected an order: a JSON object");
        assertError(send(patch("/api/orders/1"), "skip=0"), 422, "Expected an order: a JSON object");
        assertError(perform(post("/api/orders/query")), 400, SHAPE);   // no body at all
        assertOrders(seededArray());
    }

    @Test
    void aMissingOrNullDirectionSortsAscending() throws Exception {
        for (String item : List.of("{\"field\": \"amount\"}", "{\"field\": \"amount\", \"direction\": null}")) {
            List<BigDecimal> amounts = json(query("{\"skip\": 0, \"take\": 10, \"filter\": null, \"sort\": [" + item + "]}")).get("records")
                    .valueStream().map(order -> order.get("amount").decimalValue()).toList();
            assertThat(amounts).as(item).isSorted();
        }
    }

    @Test
    void countRefusesABodyItDoesNotExpect() throws Exception {
        assertError(send(post("/api/orders/count"), READ), 400, "Expected { filter }");
        assertError(send(post("/api/orders/count"), "{\"filter\": {\"field\": \"secret\", \"op\": \"empty\"}}"), 400, "Unknown field: secret");
        assertError(send(post("/api/orders/count"), "{\"filter\": {\"nope\": []}}"), 400, FILTER);
    }

    // records-edit

    @Test
    void insertThenUpdateRoundTrip() throws Exception {
        MvcResult r = send(post("/api/orders"), "{\"id\": 7, \"customer\": \"Zoë Laurent\", \"amount\": 12.5}");
        assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(201);
        JsonNode stored = json(r);
        ObjectNode expected = JSON.createObjectNode().put("id", 241).put("customer", "Zoë Laurent").putNull("country").putNull("product")
                .putNull("quantity").put("amount", 12.5).put("ordered_on", LocalDate.now(ZoneOffset.UTC).toString()).put("status", "new")
                .put("priority", false);   // the id in the body is ignored: the database assigns it
        assertThat(canonical(stored)).isEqualTo(canonical(expected));

        assertThat(send(patch("/api/orders/241"), "{\"quantity\": 3, \"priority\": true}").getResponse().getStatus()).isEqualTo(204);

        assertThat(canonical(byId(241))).isEqualTo(canonical(expected.deepCopy().put("quantity", 3).put("priority", true)));
        assertThat(canonical(byId(7))).isEqualTo(canonical(SEEDED.get(6)));   // order 7 didn't change
    }

    @Test
    void updateChangesOnlyTheFieldsItReceives() throws Exception {
        MvcResult r = send(patch("/api/orders/1"), "{\"status\": null}");
        assertThat(r.getResponse().getStatus()).isEqualTo(204);
        assertThat(body(r)).isEmpty();
        assertThat(canonical(byId(1))).isEqualTo(canonical(seededOrder(1).putNull("status")));
    }

    @Test
    void deleteRemovesOneOrder() throws Exception {
        assertThat(perform(delete("/api/orders/5")).getResponse().getStatus()).isEqualTo(204);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM orders").query(Integer.class).single()).isEqualTo(239);
        assertThat(byId(5)).isNull();
    }

    @Test
    void anUnknownOrderIs404() throws Exception {
        assertError(send(patch("/api/orders/999"), "{\"quantity\": 1}"), 404, "Unknown order");
        for (String id : List.of("999", "abc", "-1", "1.0", "99999999999999999999", "2147483648")) {
            assertError(perform(delete("/api/orders/" + id)), 404, "Unknown order");
        }
        assertOrders(seededArray());
    }

    @Test
    void aWriteWithAnUnknownFieldOrAWrongTypeIsUnprocessable() throws Exception {
        Object[][] cases = {
            {"insert: not an object", post("/api/orders"), "[1, 2]", "Expected an order: a JSON object"},
            {"insert: an unknown field", post("/api/orders"), "{\"discount\": 5}", "Unknown field: discount"},
            {"insert: a number as text", post("/api/orders"), "{\"quantity\": \"3\"}", "quantity must be a whole number or null"},
            {"insert: a fraction for a whole number", post("/api/orders"), "{\"quantity\": 1.5}", "quantity must be a whole number or null"},
            {"insert: a boolean as a whole number", post("/api/orders"), "{\"quantity\": true}", "quantity must be a whole number or null"},
            {"insert: a text as a number", post("/api/orders"), "{\"amount\": \"ten\"}", "amount must be a number or null"},
            {"insert: a date", post("/api/orders"), "{\"ordered_on\": \"02.12.2026\"}", "ordered_on must be a date (YYYY-MM-DD) or null"},
            {"insert: no such day", post("/api/orders"), "{\"ordered_on\": \"2026-02-30\"}", "ordered_on must be a date (YYYY-MM-DD) or null"},
            {"insert: a boolean", post("/api/orders"), "{\"priority\": \"yes\"}", "priority must be true or false or null"},
            {"insert: a text", post("/api/orders"), "{\"customer\": {\"first\": \"Ann\"}}", "customer must be a text or null"},
            {"update: an id in the body", patch("/api/orders/1"), "{\"id\": 2, \"quantity\": 1}", "The id can't be changed"},
            {"update: no fields", patch("/api/orders/1"), "{}", "Expected the changed fields"},
            {"update: an unknown field", patch("/api/orders/1"), "{\"discount\": 5}", "Unknown field: discount"},
            {"update: a wrong type", patch("/api/orders/1"), "{\"amount\": \"12\"}", "amount must be a number or null"},
        };
        for (Object[] c : cases) {
            MvcResult r = send((MockHttpServletRequestBuilder) c[1], (String) c[2]);
            assertThat(r.getResponse().getStatus()).as((String) c[0]).isEqualTo(422);
            assertError(r, 422, (String) c[3]);
        }
        assertOrders(seededArray());   // nothing changed
    }

    @Test
    void otherMethodsAre405WithThePathsMethods() throws Exception {
        MvcResult r = send(put("/api/orders/1"), "{\"quantity\": 1}");
        assertError(r, 405, null);
        assertThat(r.getResponse().getHeader(HttpHeaders.ALLOW)).contains("PATCH").contains("DELETE").doesNotContain("PUT");
        assertThat(perform(get("/api/orders/query")).getResponse().getStatus()).isEqualTo(405);
    }

    // Demo only

    @Test
    void theDemoFailsAWriteOnRequestAndNeverARead() throws Exception {
        assertError(send(patch("/api/orders/1").header("X-Demo-Fail", "1"), "{\"quantity\": 1}"), 503, "The demo failed this write on purpose");
        assertThat(send(post("/api/orders").header("X-Demo-Fail", "1"), "{}").getResponse().getStatus()).isEqualTo(503);
        assertThat(perform(delete("/api/orders/1").header("X-Demo-Fail", "1")).getResponse().getStatus()).isEqualTo(503);
        assertThat(perform(get("/api/orders").header("X-Demo-Fail", "1")).getResponse().getStatus()).isEqualTo(200);
        assertThat(send(post("/api/orders/query").header("X-Demo-Fail", "1"), READ).getResponse().getStatus()).isEqualTo(200);
        assertThat(send(post("/api/orders/count").header("X-Demo-Fail", "1"), "{\"filter\": null}").getResponse().getStatus()).isEqualTo(200);
        assertOrders(seededArray());
    }

    @Test
    void startOverRestoresTheSeededOrders() throws Exception {
        assertThat(send(patch("/api/orders/1"), "{\"quantity\": 99}").getResponse().getStatus()).isEqualTo(204);
        assertThat(perform(delete("/api/orders/2")).getResponse().getStatus()).isEqualTo(204);
        assertThat(json(send(post("/api/orders"), "{}")).get("id").asInt()).isEqualTo(241);

        assertError(perform(post("/demo/orders/reset").header("Sec-Fetch-Site", "cross-site")), 403, "Start over works from this site's page only");
        assertThat(perform(post("/demo/orders/reset")).getResponse().getStatus()).isEqualTo(403);   // no Sec-Fetch-Site: an old browser or a script
        assertThat(byId(1).get("quantity").asInt()).isEqualTo(99);
        MvcResult reset = perform(post("/demo/orders/reset").header("Sec-Fetch-Site", "same-origin"));   // no CSRF token needed
        assertThat(reset.getResponse().getStatus()).isEqualTo(204);
        assertThat(body(reset)).isEmpty();

        assertOrders(seededArray());
        // As AUTOINCREMENT: an id is never used twice, even after a reset
        assertThat(json(send(post("/api/orders"), "{}")).get("id").asInt()).isEqualTo(242);
        assertThat(perform(get("/demo/orders/reset")).getResponse().getStatus()).isEqualTo(405);
    }

    @Test
    void theDataPanelShowsTheRowCountAndWhatChanged() throws Exception {
        assertThat(body(perform(get("/demo/stored/records-load")))).isEqualTo("{\"orders\":\"240 rows\"}");
        assertThat(body(perform(get("/demo/stored/records-query")))).isEqualTo("{\"orders\":\"240 rows\"}");
        send(patch("/api/orders/1"), "{\"quantity\": 99, \"status\": \"new\"}");
        perform(delete("/api/orders/2"));
        JsonNode added = json(send(post("/api/orders"), "{\"customer\": \"Ann\"}"));
        ObjectNode changed = JSON.createObjectNode();
        changed.set("changed", JSON.createArrayNode().add("quantity").add("status"));
        changed.setAll((ObjectNode) byId(1));
        JsonNode expected = JSON.valueToTree(Map.of("orders", "240 rows", "added", List.of(added), "changed", List.of(changed), "removed", List.of(2)));
        JsonNode stored = json(perform(get("/demo/stored/records-edit")));
        assertThat(canonical(stored)).isEqualTo(canonical(expected));
        assertThat(stored.propertyNames()).containsExactly("orders", "added", "changed", "removed");
        assertThat(stored.get("changed").get(0).propertyNames().iterator().next()).isEqualTo("changed");
    }
}
