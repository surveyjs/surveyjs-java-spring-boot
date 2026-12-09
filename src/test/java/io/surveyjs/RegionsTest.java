package io.surveyjs;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import io.surveyjs.demo.CodePanel;
import io.surveyjs.demo.CodePanel.Region;
import io.surveyjs.tools.Check;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The comments on the pitfalls that corrupt data or leak it are inside the regions the docs show, and every region the
 * manifest lists exists in the example's files.
 */
class RegionsTest {

    static final String EXAMPLES = "src/main/java/io/surveyjs/examples/";
    static final String FILTER_TREE = "src/main/java/io/surveyjs/integration/FilterTree.java";

    static final String RAW_BODY = "Decode the raw body so that empty JSON objects stay objects";
    /** A JsonNode body, never a DTO: binding to a class would drop the keys it doesn't name and turn {} into null. */
    static final String DECODE = "JsonNode";

    static String region(String file, String id) {
        String path = file.startsWith("src/") ? file : EXAMPLES + file;
        Region found = CodePanel.regions(path).get(id);
        assertThat(found).as(file + " has sjs:" + id).isNotNull();
        assertThat(found.end()).as("sjs:" + id + " is closed").isPositive();
        return found.code();
    }

    /** The texts are the reference's DisplayedRegionsTest (the meta prompt's "The comments a test checks"), with this
     *  platform's code for the reference's part. */
    @Test
    void thePitfallCommentsAreInsideTheRegions() {
        Object[][] pitfalls = {
            {"SaveResponseController.java", "save-response.server", List.of(RAW_BODY, DECODE)},
            {"LoadDefinitionVariablesDataController.java", "load-definition-variables-data.server",
                    List.of("Return an empty JSON object when there are no saved answers", "createObjectNode()")},
            {"ResumeProgressController.java", "resume-progress.server", List.of(RAW_BODY, DECODE)},
            {"StoreFilesController.java", "store-files.server", List.of("Use a generated storage key and keep the original filename as metadata")},
            {"StoreFilesController.java", "store-files.download", List.of("Use the same status for missing and inaccessible files to conceal their existence",
                    "NOT_FOUND", "nosniff", "sandbox")},
            {"RelationalStorageController.java", "relational-storage.server", List.of(RAW_BODY, DECODE)},
            {"DashboardController.java", "dashboard.server", List.of("Reuse the stored JSON text when returning answers alone")},
            {"CreatorLoadSaveController.java", "creator-load-save.server", List.of(RAW_BODY, DECODE)},
            {"VariablePresetsController.java", "variable-presets.server", List.of(RAW_BODY, DECODE)},
            {"ValidateResponseController.java", "validate-response.server", List.of(RAW_BODY, DECODE,
                    "An empty JSON object is the validator's success result")},
            {"LintDefinitionController.java", "lint-definition.server", List.of(RAW_BODY, DECODE)},
            {"RecordsQueryController.java", "records-query.server", List.of("Use the order ID to break ties",
                    "Count all matching orders before taking a page")},
            {FILTER_TREE, "records-query.filter", List.of("Include null values in negated comparisons",
                    "Apply trimmed, case-insensitive text equality")},
            {"RecordsEditController.java", "records-edit.server", List.of("Return the saved order so that the matrix can use its assigned ID",
                    "Update only the fields sent by the client")},
        };
        for (Object[] pitfall : pitfalls) {
            String code = region((String) pitfall[0], (String) pitfall[1]);
            @SuppressWarnings("unchecked")
            List<String> comments = (List<String>) pitfall[2];
            for (String comment : comments) {
                assertThat(code).as("sjs:" + pitfall[1] + " lost: " + comment).contains(comment);
            }
        }
    }

    /** This platform's own: Option A escapes with th:inline, editing is an editor's action, the relational save is one
     *  transaction, and every value of a filter reaches SQL as a named parameter, with LIKE's own characters escaped. */
    @Test
    void theSpringPitfallsAreInTheRegions() {
        assertThat(region("LoadDefinitionVariablesDataController.java", "load-definition-variables-data.server")).contains("th:inline");
        assertThat(region("CreatorLoadSaveController.java", "creator-load-save.server")).contains("hasAuthority('edit-forms')");
        assertThat(region("VariablePresetsController.java", "variable-presets.server")).contains("hasAuthority('edit-forms')");
        assertThat(region("RelationalStorageController.java", "relational-storage.server")).contains("@Transactional");
        assertThat(region(FILTER_TREE, "records-query.filter")).contains("bind.apply(").contains("ESCAPE '!'");
    }

    @Test
    void everyRegionTheManifestListsIsInTheExamplesFiles() {
        JsonNode manifest = TestSupport.json(PagesTest.read("surveyjs-integration.json"));
        for (JsonNode step : manifest.get("steps")) {
            JsonNode files = step.get("files");
            for (JsonNode id : step.get("regions")) {
                boolean found = files.propertyNames().stream()
                        .filter(role -> role.equals("client") || role.startsWith("server"))
                        .map(role -> CodePanel.regions(files.get(role).asString()))
                        .anyMatch(regions -> regions.containsKey(id.asString()));
                assertThat(found).as(step.get("slug").asString() + ": sjs:" + id.asString()).isTrue();
            }
            for (String role : files.propertyNames()) {
                Map<String, Region> regions = CodePanel.regions(files.get(role).asString());
                regions.values().forEach(region -> {
                    assertThat(region.count()).as(files.get(role).asString() + " sjs:" + region.id() + " appears once").isEqualTo(1);
                    assertThat(region.nested()).as("sjs:" + region.id() + " is not nested").isFalse();
                });
            }
        }
    }

    @Test
    void theCheckToolFindsNothingButTheMissingReadme() throws IOException {
        List<String> errors = Check.check(true);
        assertThat(errors.stream().filter(error -> !error.contains("README")).toList()).isEmpty();
    }
}
