package io.surveyjs.examples;

import java.util.Map;

import io.surveyjs.integration.Orders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Add, Edit, and Delete Records: POST /api/orders, PATCH and DELETE /api/orders/{id}. The list reads with GET
 * /api/orders (RecordsLoadController) and writes one record at a time here.
 *
 * <p>The bodies are read as text: a body that isn't JSON gets the endpoint's own 422, as in the reference.
 */
@RestController
public class RecordsEditController {

    private final JdbcClient jdbc;
    private final Orders orders;

    public RecordsEditController(JdbcClient jdbc, Orders orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    // #region sjs:records-edit.server
    @PostMapping("/api/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addOrder(@RequestBody(required = false) String body) {
        Map<String, Object> values = Orders.newValues(body, Map.of("ordered_on", Orders.today(), "status", "new"));
        // Return the saved order so that the matrix can use its assigned ID
        return orders.insert(values);
    }

    @PatchMapping("/api/orders/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeOrder(@PathVariable String id, @RequestBody(required = false) String body) {
        // Update only the fields sent by the client
        if (orders.update(id, Orders.changedValues(body)) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order");
        }
    }

    @DeleteMapping("/api/orders/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteOrder(@PathVariable String id) {
        if (jdbc.sql("DELETE FROM orders WHERE id = ?").param(Orders.id(id)).update() == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order");
        }
    }
    // #endregion
}
