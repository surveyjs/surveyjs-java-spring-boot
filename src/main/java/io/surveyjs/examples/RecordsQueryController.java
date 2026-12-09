package io.surveyjs.examples;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.surveyjs.integration.FilterTree;
import io.surveyjs.integration.FilterTree.Field;
import io.surveyjs.integration.FilterTree.Where;
import io.surveyjs.integration.ReadRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Filter, Sort, and Paginate on the Server: POST /api/orders/query answers one page and the total, POST
 * /api/orders/count the total alone. The list sends its filter as a tree (toFilterTree), never as an expression.
 *
 * <p>The bodies are read as text: a body that isn't JSON gets the endpoint's own 400, as in the reference.
 */
@RestController
public class RecordsQueryController {

    private final JdbcClient jdbc;

    public RecordsQueryController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // #region sjs:records-query.server
    // Map allowed filter and sort fields to database columns and types
    static final Map<String, Field> ORDER_FIELDS = Map.of("id", new Field("id", "number"),
            "customer", new Field("customer", "string"), "country", new Field("country", "string"),
            "product", new Field("product", "string"), "quantity", new Field("quantity", "number"),
            "amount", new Field("amount", "number"), "ordered_on", new Field("ordered_on", "date"),
            "status", new Field("status", "string"), "priority", new Field("priority", "boolean"));

    // Accept the filter tree in the POST body for a read-only query
    @PostMapping("/api/orders/query")
    public Map<String, Object> queryOrders(@RequestBody(required = false) String body) {
        // Use the order ID to break ties so that the order stays consistent across pages
        ReadRequest read = ReadRequest.parse(body, ORDER_FIELDS, "id");
        Where where = FilterTree.where(read.filter(), ORDER_FIELDS);
        // Count all matching orders before taking a page
        long total = jdbc.sql("SELECT COUNT(*) FROM orders WHERE " + where.sql()).params(where.params()).query(Long.class).single();
        String orderBy = read.sort().stream().map(sort -> FilterTree.orderBy(ORDER_FIELDS.get(sort.field()), sort.direction()))
                .collect(Collectors.joining(", "));
        List<Map<String, Object>> records = jdbc.sql("SELECT * FROM orders WHERE " + where.sql() + " ORDER BY " + orderBy
                        + " LIMIT :take OFFSET :skip").params(where.params()).param("take", read.take()).param("skip", read.skip())
                .query().listOfRows();
        return Map.of("records", records, "total", total);
    }
    // #endregion

    // POST /api/orders/count — { filter } → { total }: the Filter Control's "Show N items", without reading the records
    @PostMapping("/api/orders/count")
    public Map<String, Long> countOrders(@RequestBody(required = false) String body) {
        Where where = FilterTree.where(ReadRequest.filterFrom(body), ORDER_FIELDS);   // 400 { error } unless the body fits
        return Map.of("total", jdbc.sql("SELECT COUNT(*) FROM orders WHERE " + where.sql()).params(where.params()).query(Long.class).single());
    }
}
