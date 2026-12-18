package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.studyeasy.hrassistant.support.ApiTest;
import org.studyeasy.hrassistant.support.Data;
import tools.jackson.databind.JsonNode;

/**
 * The publishing endpoints that are decided before any document is touched: who may call them, and what a bad
 * file or bad details get back. No database and no model: Horilla is the fake server.
 */
class PolicyEndpointsTest extends ApiTest {

    static final String ID = "3f2c9d6e-1c1b-4c58-9d0e-0a7d5a1b2c3d";
    static final String PERM = "/api/v1/base/check-user-level";

    @BeforeEach
    void horillaFacts() {
        HORILLA.json("/api/v1/employee/employees/25/", Data.MAYA_RECORD);
        HORILLA.json("/api/v1/employee/employee-work-information/7/", Data.MAYA_WORK_RECORD);
    }

    private static void grants(String... permissions) {
        for (String p : permissions) {
            HORILLA.json(PERM + "?perm=employee." + p + "_policy", 200, "");
        }
    }

    static Stream<Arguments> endpoints() {
        return Stream.of(
                Arguments.of("GET", "/v1/policies", ""),
                Arguments.of("POST", "/v1/policies?filename=a.md", "# x"),
                Arguments.of("GET", "/v1/policies/" + ID, ""),
                Arguments.of("POST", "/v1/policies/" + ID + "/publish", "{}"),
                Arguments.of("POST", "/v1/policies/" + ID + "/reindex", ""),
                Arguments.of("POST", "/v1/policies/" + ID + "/withdraw", ""),
                Arguments.of("DELETE", "/v1/policies/" + ID, ""));
    }

    private MockHttpServletRequestBuilder request(String method, String path, String body) {
        return switch (method) {
            case "GET" -> asMaya(get(path));
            case "DELETE" -> asMaya(delete(path));
            default -> asMaya(post(path)).content(body);
        };
    }

    private MockHttpServletResponse call(String method, String path, String body) throws Exception {
        return mvc.perform(request(method, path, body)).andReturn().getResponse();
    }

    private JsonNode detail(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).path("detail");
    }

    @ParameterizedTest
    @MethodSource("endpoints")
    void anEmployeeCannotCallAnyPublishingEndpoint(String method, String path, String body) throws Exception {
        HORILLA.json(PERM, 400, "{\"error\":\"no\"}");
        MockHttpServletResponse response = call(method, path, body);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(detail(response).path("code").asString()).isEqualTo("forbidden");
    }

    private static MockHttpServletRequestBuilder bare(String method, String path, String body) {
        return switch (method) {
            case "GET" -> get(path);
            case "DELETE" -> delete(path);
            default -> post(path).content(body);
        };
    }

    @ParameterizedTest
    @MethodSource("endpoints")
    void signedOutAndMissingSecretAreRefused(String method, String path, String body) throws Exception {
        assertThat(mvc.perform(bare(method, path, body).header("X-Assistant-Secret", "w".repeat(40))
                .header("X-Horilla-Token", Data.TOKEN)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(bare(method, path, body).header("X-Assistant-Secret", Data.SECRET))
                .andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(bare(method, path, body)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }

    @Test
    void eachEndpointAsksHorillaForItsOwnPermission() throws Exception {
        HORILLA.json(PERM, 400, "{}");
        call("GET", "/v1/policies/" + ID, "");
        call("POST", "/v1/policies/" + ID + "/withdraw", "");
        call("DELETE", "/v1/policies/" + ID, "");
        var asked = HORILLA.seenOn(PERM).stream().map(s -> s.query() + " " + s.authorization()).toList();
        assertThat(asked).containsExactly("perm=employee.add_policy Bearer maya-token",
                "perm=employee.change_policy Bearer maya-token", "perm=employee.delete_policy Bearer maya-token");
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 204, 301, 400, 401, 403, 404, 500})
    void anythingButAClearYesIsNo(int status) throws Exception {
        HORILLA.json(PERM + "?perm=employee.add_policy", status, "");
        assertThat(call("GET", "/v1/policies", "").getStatus()).isEqualTo(403);
        assertThat(call("GET", "/v1/policies/access", "").getContentAsString()).contains("\"can_publish\":false");
    }

    @Test
    void theRoleInMobileHomeGrantsNothing() throws Exception {
        HORILLA.json("/api/v1/mobile/home/", "{\"employee\":{\"id\":25,\"name\":\"Maya Collins\"},\"capabilities\":"
                + "{\"role\":\"admin\",\"permissions\":{\"approve_leave\":true,\"add_policy\":true}}}");
        HORILLA.json(PERM, 400, "{}");
        assertThat(call("GET", "/v1/policies", "").getStatus()).isEqualTo(403);
    }

    @Test
    void permissionIsAskedAgainOnEveryRequest() throws Exception {
        HORILLA.json(PERM, 400, "{}");
        call("GET", "/v1/policies", "");
        call("GET", "/v1/policies", "");
        assertThat(HORILLA.seenOn(PERM)).hasSize(2);
    }

    @Test
    void accessAnswersYesOrNo() throws Exception {
        assertThat(call("GET", "/v1/policies/access", "").getContentAsString()).contains("\"can_publish\":false");
        grants("add");
        assertThat(call("GET", "/v1/policies/access", "").getContentAsString()).contains("\"can_publish\":true");
    }

    static Stream<Arguments> badFiles() {
        return Stream.of(
                Arguments.of("notes.txt", "hello", 415, "unsupported_type"),
                Arguments.of("a.pdf", "this is not a pdf", 415, "unsupported_type"),
                Arguments.of("a.pdf", "%PDF-1.7 and then nothing", 400, "damaged"),
                Arguments.of("a.docx", "plain text", 415, "unsupported_type"),
                Arguments.of("a.md", "   \n ", 400, "empty"));
    }

    @ParameterizedTest
    @MethodSource("badFiles")
    void badFilesAreRefusedWithAReason(String name, String content, int status, String code) throws Exception {
        grants("add");
        MockHttpServletResponse response = call("POST", "/v1/policies?filename=" + name, content);
        assertThat(response.getStatus()).isEqualTo(status);
        JsonNode detail = detail(response);
        assertThat(detail.path("code").asString()).isEqualTo(code);
        assertThat(detail.path("message").asString()).isNotBlank();
    }

    @Test
    void aFileOverTenMegabytesIsRefused() throws Exception {
        grants("add");
        byte[] big = new byte[10 * 1024 * 1024 + 1];
        MockHttpServletResponse response = mvc.perform(asMaya(post("/v1/policies?filename=big.md")).content(big))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(detail(response).path("code").asString()).isEqualTo("too_large");
    }

    @Test
    void theUploadNeedsAFileName() throws Exception {
        grants("add");
        assertThat(call("POST", "/v1/policies", "x").getStatus()).isEqualTo(422);
    }

    static Stream<Arguments> wrongDetails() {
        String ok = "\"doc_key\":\"NW-1\",\"title\":\"T\",\"version\":\"1.0\",\"effective_from\":\"2026-01-01\","
                + "\"company_id\":1,\"offices\":[],\"contract_types\":[],\"audience\":\"all\"";
        return Stream.of(
                Arguments.of("{" + ok.replace("\"company_id\":1,", "") + "}", "company_id"),
                Arguments.of("{" + ok.replace("2026-01-01", "yesterday") + "}", "effective_from"),
                Arguments.of("{" + ok.replace("\"audience\":\"all\"", "\"audience\":\"everyone\"") + "}", "audience"),
                Arguments.of("{" + ok.replace("\"offices\":[]", "\"offices\":[\"Paris\"]") + "}", "offices"),
                Arguments.of("{" + ok.replace("\"doc_key\":\"NW-1\"", "\"doc_key\":\"bad key!\"") + "}", "doc_key"),
                Arguments.of("{" + ok + ",\"status\":\"published\"}", "status"),
                Arguments.of("{" + ok + ",\"effective_to\":\"2025-01-01\"}", "dates"),
                Arguments.of("not json", "body"));
    }

    @ParameterizedTest
    @MethodSource("wrongDetails")
    void badOrForgedDetailsPublishNothing(String body, String field) throws Exception {
        grants("add");
        MockHttpServletResponse response = call("POST", "/v1/policies/" + ID + "/publish", body);
        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(detail(response).path("code").asString()).isEqualTo("invalid_details");
        assertThat(detail(response).path("message").asString()).contains(field);
    }

    @Test
    void aPublisherCanPublishOnlyForTheirOwnCompany() throws Exception {
        grants("add");
        String body = "{\"doc_key\":\"NW-1\",\"title\":\"T\",\"version\":\"1.0\",\"effective_from\":\"2026-01-01\","
                + "\"company_id\":4,\"offices\":[],\"contract_types\":[],\"audience\":\"all\"}";
        MockHttpServletResponse response = call("POST", "/v1/policies/" + ID + "/publish", body);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(detail(response).path("message").asString()).contains("own company");
    }

    @Test
    void aPublisherWithNoCompanyInHorillaIsTurnedAway() throws Exception {
        grants("add");
        HORILLA.json("/api/v1/employee/employees/25/", "{\"id\":25,\"employee_work_info_id\":null}");
        assertThat(call("GET", "/v1/policies", "").getStatus()).isEqualTo(403);
    }

    @Test
    void horillaMaySendTheWorkRecordIdAsText() throws Exception {
        grants("add");
        HORILLA.json("/api/v1/employee/employees/25/", "{\"id\":25,\"employee_work_info_id\":\"7\"}");
        String body = "{\"doc_key\":\"NW-1\",\"title\":\"T\",\"version\":\"1.0\",\"effective_from\":\"2026-01-01\","
                + "\"company_id\":4,\"offices\":[],\"contract_types\":[],\"audience\":\"all\"}";
        MockHttpServletResponse response = call("POST", "/v1/policies/" + ID + "/publish", body);
        assertThat(detail(response).path("message").asString()).contains("own company"); // the company was found
    }

    @Test
    void anInvalidDocumentIdIsAnInputError() throws Exception {
        grants("add");
        assertThat(call("GET", "/v1/policies/not-a-uuid", "").getStatus()).isEqualTo(422);
    }
}
