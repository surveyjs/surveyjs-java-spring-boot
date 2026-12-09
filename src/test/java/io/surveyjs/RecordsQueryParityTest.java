package io.surveyjs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import io.surveyjs.storage.Seeder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * POST /api/orders/query returns the records survey-core's own list returns when it filters and sorts the same orders
 * itself: shared/seed/records-parity.json, written by shared/seed/records-parity.mjs. The reference's
 * RecordsQueryParityTest.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class RecordsQueryParityTest extends TestSupport {

    /**
     * The cases H2 can't answer as the list does: what differs ("order": the same records in another order; "records":
     * other records) and why. Each still runs, and a case that starts to match fails, so it leaves this list. The
     * reference also lists "contains non-ASCII, lower case": H2's LOWER() folds É to é, so it matches here.
     */
    static final Map<String, String[]> DIFFERENCES = Map.of(
            "anyof and not anyof", new String[] {"order", "Sorted by customer: H2 compares code points, so names that start with Á, Å, É"
                    + " or Ø sort after Z. The list sorts with localeCompare(), which puts them among A, E and O."},
            "sort text with _ and -", new String[] {"order", "H2 sorts '-' (U+002D) before '_' (U+005F). The list's localeCompare() puts"
                    + " '_' first: 'USB_C hub' before 'USB-C cable'."},
            "sort non-ASCII names", new String[] {"order", "H2 compares code points, so names that start with Á, Å, É or Ø sort after Z."
                    + " The list sorts with localeCompare(), which puts them among A, E and O."});

    @Autowired
    MockMvc mvc;

    @Autowired
    Seeder seeder;

    @Autowired
    DataSource dataSource;

    record Answer(List<Integer> ids, int total) {
    }

    Answer answer(JsonNode c) throws Exception {
        List<Integer> ids = new ArrayList<>();
        Integer total = null;
        for (int skip = 0; total == null || skip < total; skip += 100) {
            ObjectNode body = JSON.createObjectNode().put("skip", skip).put("take", 100);
            body.set("filter", c.get("filter"));
            body.set("sort", c.get("sort"));
            MvcResult r = mvc.perform(post("/api/orders/query").contentType(MediaType.APPLICATION_JSON).content(body.toString())).andReturn();
            assertThat(r.getResponse().getStatus()).as(c.get("name").asString() + ": " + body(r)).isEqualTo(200);
            JsonNode page = json(r);
            total = page.get("total").asInt();
            page.get("records").forEach(order -> ids.add(order.get("id").asInt()));
        }
        return new Answer(ids, total);
    }

    static List<JsonNode> cases() throws Exception {
        return JSON.readTree(Files.readString(Path.of("shared", "seed", "records-parity.json"))).get("cases").valueStream().toList();
    }

    @Test
    void theServerFiltersAndSortsAsTheListDoes() throws Exception {
        seeder.seedOrders(dataSource);   // RecordsTest shares this context and its database
        List<String> failures = new ArrayList<>();
        int matched = 0;
        for (JsonNode c : cases()) {
            String name = c.get("name").asString();
            List<Integer> expected = c.get("ids").valueStream().map(JsonNode::asInt).toList();
            Answer answer = answer(c);
            if (DIFFERENCES.containsKey(name)) {
                String kind = DIFFERENCES.get(name)[0];
                if (answer.ids().equals(expected)) {
                    failures.add(name + " matches the list now: remove it from DIFFERENCES");
                } else if (kind.equals("order") && !Set.copyOf(answer.ids()).equals(Set.copyOf(expected))) {
                    failures.add(name + ": not the same records in another order");
                }
                continue;
            }
            if (answer.total() != expected.size() || !answer.ids().equals(expected)) {
                failures.add(name + " (" + c.get("expression").asString() + "): expected " + expected + ", got " + answer.ids());
                continue;
            }
            matched++;
        }
        assertThat(failures).isEmpty();
        assertThat(matched).isEqualTo(cases().size() - DIFFERENCES.size());
    }

    @Test
    void everyCaseInDifferencesIsInTheFixture() throws Exception {
        assertThat(cases().stream().map(c -> c.get("name").asString()).collect(Collectors.toSet())).containsAll(DIFFERENCES.keySet());
    }
}
