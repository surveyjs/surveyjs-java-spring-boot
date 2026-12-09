package io.surveyjs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import com.zaxxer.hikari.HikariDataSource;
import io.surveyjs.config.SurveyJsProperties;
import io.surveyjs.storage.DatabaseConfig;
import io.surveyjs.storage.Seeder;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The reference's RecordsSandboxTest: on the demo each visitor writes to their own copy of the seeded orders, and a
 * sandbox made before the orders table existed starts over from the seed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = "surveyjs.demo-mode=true")
class RecordsSandboxTest extends TestSupport {

    @Autowired
    MockMvc mvc;

    @Autowired
    SurveyJsProperties settings;

    @Autowired
    Seeder seeder;

    @Autowired
    JdbcClient jdbc;

    /** A new visitor: no cookie, so the server issues a demo_sid. */
    String newVisitor() throws Exception {
        MvcResult r = mvc.perform(get("/api/orders")).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        return cookieValue(setCookie(r.getResponse().getHeaders("Set-Cookie"), "demo_sid"));
    }

    static Cookie[] as(String sid) {
        return new Cookie[] {user("alice"), new Cookie("demo_sid", sid)};
    }

    JsonNode orders(String sid) throws Exception {
        return json(mvc.perform(get("/api/orders").cookie(as(sid))).andReturn());
    }

    int status(org.springframework.test.web.servlet.RequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    @Test
    void oneVisitorsWritesDoNotShowForAnother() throws Exception {
        String ann = newVisitor();
        String ben = newVisitor();
        assertThat(ann).isNotEqualTo(ben);
        assertThat(status(patch("/api/orders/1").cookie(as(ann)).contentType(MediaType.APPLICATION_JSON).content("{\"quantity\": 99}"))).isEqualTo(204);
        assertThat(status(delete("/api/orders/2").cookie(as(ann)))).isEqualTo(204);
        assertThat(status(post("/api/orders").cookie(as(ann)).contentType(MediaType.APPLICATION_JSON).content("{\"customer\": \"Ann\"}")))
                .isEqualTo(201);

        JsonNode annOrders = orders(ann);
        assertThat(annOrders.get(0).get("quantity").asInt()).isEqualTo(99);
        assertThat(annOrders.valueStream().noneMatch(order -> order.get("id").asInt() == 2)).isTrue();
        assertThat(annOrders.get(annOrders.size() - 1).get("id").asInt()).isEqualTo(241);
        assertThat(RecordsTest.canonical(orders(ben))).isEqualTo(RecordsTest.canonical(RecordsTest.seededArray()));
        // The seeded database itself doesn't change
        assertThat(jdbc.sql("SELECT COUNT(*) FROM orders").query(Integer.class).single()).isEqualTo(240);
        assertThat(jdbc.sql("SELECT quantity FROM orders WHERE id = 1").query(Integer.class).single())
                .isEqualTo(RecordsTest.SEEDED.get(0).get("quantity").asInt());
    }

    /**
     * A database at sandbox/<sid>/database, as a sandbox made by an earlier version of the app left it, with its
     * last-used marker: without one, SandboxPruner's first run (at context start) removes it as unused.
     */
    HikariDataSource sandboxDatabase(String sid) throws IOException {
        Path folder = settings.sandboxDir().resolve(sid);
        Files.createDirectories(folder);
        Files.createFile(folder.resolve("last-used"));
        return DatabaseConfig.pool(folder.resolve("database"), 1);
    }

    /** H2 SHUTDOWN, then the pool: the app can open the files only once this process has closed them. */
    static void shutdown(HikariDataSource pool) {
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("SHUTDOWN");
        } catch (SQLException closed) {
            // SHUTDOWN closes the connection before try-with-resources does
        }
        pool.close();
    }

    @Test
    void aSandboxMadeBeforeTheOrdersTableIsReplaced() throws Exception {
        String sid = UUID.randomUUID().toString().replace("-", "");
        assertThat(settings.sandboxDir().resolve(sid)).doesNotExist();
        HikariDataSource old = sandboxDatabase(sid);
        try (Connection connection = old.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers (email VARCHAR(255) PRIMARY KEY)");
            statement.execute("INSERT INTO customers (email) VALUES ('kept@example.com')");
        }
        shutdown(old);

        assertThat(RecordsTest.canonical(orders(sid))).isEqualTo(RecordsTest.canonical(RecordsTest.seededArray()));
        JsonNode stored = json(mvc.perform(get("/demo/stored/async-functions").cookie(as(sid))).andReturn());
        assertThat(stored.get("customers").toString()).doesNotContain("kept@example.com");
    }

    @Test
    void aSandboxWithEveryTableKeepsItsData() throws Exception {
        String sid = UUID.randomUUID().toString().replace("-", "");
        HikariDataSource current = sandboxDatabase(sid);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(current);
        seeder.seed(current);
        JdbcClient.create(current).sql("UPDATE orders SET quantity = 7 WHERE id = 1").update();
        shutdown(current);

        assertThat(orders(sid).get(0).get("quantity").asInt()).isEqualTo(7);
        assertThat(settings.sandboxDir().resolve(sid).resolve("database").resolve("surveyjs.mv.db")).isRegularFile();
    }
}
