package io.surveyjs.examples;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Load All Records into the Client: GET /api/orders, every order for the list to filter, sort and page in the browser.
 * records-edit reads with it too.
 */
@RestController
public class RecordsLoadController {

    private final JdbcClient jdbc;

    public RecordsLoadController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // #region sjs:records-load.server
    // Return the full dataset for client-side filtering, sorting, and pagination
    @GetMapping("/api/orders")
    public List<Map<String, Object>> loadOrders() {
        return jdbc.sql("SELECT * FROM orders ORDER BY id").query().listOfRows();
    }
    // #endregion
}
