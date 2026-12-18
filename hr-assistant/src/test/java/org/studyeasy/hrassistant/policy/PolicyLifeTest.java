package org.studyeasy.hrassistant.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.PgApiTest;
import tools.jackson.databind.JsonNode;

/**
 * The whole life of a document through the HTTP API, with the real worker steps (reading in a separate JVM,
 * the real models) and a throwaway PostgreSQL: upload, review, publish, ask, withdraw, delete.
 * Horilla is the fake server; Claude is off, so answers are the quoted rules.
 */
@Tag("pgvector")
class PolicyLifeTest extends PgApiTest {

    static final String PERM = "/api/v1/base/check-user-level";
    // Without Claude the words are the employee's own; the handbook's words find the London and Berlin rules.
    // (With the employee's own sentence the best rule is the standard one, 4.3.1: see docs/RAG.md.)
    static final String CARRY = "annual leave carry over unused days and deadline to use them";
    static final String DETAILS = "{\"doc_key\":\"NW-HR-POL-001\",\"title\":\"Handbook\",\"version\":\"3.0\","
            + "\"company_id\":1,\"effective_from\":\"2026-01-01\",\"offices\":[\"London\",\"Berlin\"],\"audience\":\"all\"}";

    @Autowired
    PolicyWorker worker;
    @Autowired
    JdbcClient jdbc;
    @Value("${assistant.policy.files-dir}")
    String filesDir;

    @BeforeEach
    void setUp() throws IOException {
        jdbc.sql("DELETE FROM policy_chunk").update();
        jdbc.sql("DELETE FROM policy_document").update();
        jdbc.sql("DELETE FROM policy_audit").update();
        Path folder = Path.of(filesDir);
        Files.createDirectories(folder);
        try (Stream<Path> old = Files.list(folder)) {
            for (Path p : old.toList()) {
                Files.delete(p);
            }
        }
        for (String p : List.of("add", "change", "delete")) {
            HORILLA.json(PERM + "?perm=employee." + p + "_policy", 200, "");
        }
        employee(25, 7, "London", "Full-time", 1, "Maya");
    }

    /** Horilla's answers for one person: who they are and where they work. */
    static void employee(int id, int record, String office, String contract, int company, String name) {
        HORILLA.json("/api/v1/mobile/home/", "{\"employee\":{\"id\":" + id + ",\"name\":\"" + name
                + "\"},\"capabilities\":{\"role\":\"employee\",\"permissions\":{}}}");
        HORILLA.json("/api/v1/employee/employees/" + id + "/", "{\"id\":" + id + ",\"employee_work_info_id\":" + record + "}");
        HORILLA.json("/api/v1/employee/employee-work-information/" + record + "/", "{\"employee_id\":" + id
                + ",\"company_id\":" + company + ",\"company_name\":\"Northwind Analytics\",\"location\":\"" + office
                + "\",\"employee_type_name\":\"" + contract + "\"}");
        HORILLA.json("/api/v1/employee/list/employees/", Data.NAMES);
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }

    private JsonNode upload(byte[] data, String name) throws Exception {
        MockHttpServletResponse response = mvc.perform(asMaya(post("/v1/policies?filename=" + name)).content(data))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return body(response);
    }

    private JsonNode finished(String id) throws Exception {
        while (worker.processNext()) {
            // the worker's own loop, one document at a time
        }
        return body(mvc.perform(asMaya(get("/v1/policies/" + id))).andReturn().getResponse());
    }

    private MockHttpServletResponse send(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder r)
            throws Exception {
        return mvc.perform(asMaya(r)).andReturn().getResponse();
    }

    private static byte[] sample(String name) throws IOException {
        return Files.readAllBytes(Path.of("sample_docs", name));
    }

    @Test
    void theWholeLifeOfADocument() throws Exception {
        JsonNode first = upload(sample("handbook_v3.0.md"), "h.md");
        assertThat(first.path("status").asString()).isEqualTo("processing");
        assertThat(first.path("already_uploaded").asBoolean()).isFalse();
        String id = first.path("id").asString();

        JsonNode ready = finished(id);
        assertThat(ready.path("status").asString()).isEqualTo("ready");
        assertThat(ready.path("suggested").path("version").asString()).isEqualTo("3.0");
        assertThat(ready.path("sections")).isNotEmpty();
        assertThat(askBody(CARRY).path("sources")).isEmpty(); // nothing is searchable before Publish

        JsonNode again = upload(sample("handbook_v3.0.md"), "h.md");
        assertThat(again.path("already_uploaded").asBoolean()).isTrue();
        assertThat(again.path("id").asString()).isEqualTo(id);

        String path = "/v1/policies/" + id;
        assertThat(body(send(post(path + "/publish").content(DETAILS))).path("status").asString()).isEqualTo("published");
        assertThat(send(post(path + "/publish").content(DETAILS)).getStatus()).isEqualTo(409);

        assertThat(askBody(CARRY).path("sources")).hasSize(1);
        assertThat(send(post(path + "/reindex")).getStatus()).isEqualTo(200);
        assertThat(finished(id).path("status").asString()).isEqualTo("published");
        assertThat(askBody(CARRY).path("sources")).hasSize(1);

        assertThat(body(send(post(path + "/withdraw"))).path("status").asString()).isEqualTo("withdrawn");
        assertThat(send(post(path + "/withdraw")).getStatus()).isEqualTo(409); // withdrawn already

        assertThat(askBody(CARRY).path("reply").asString()).contains("can't find that");
        try (Stream<Path> files = Files.list(Path.of(filesDir))) {
            assertThat(files.count()).isEqualTo(1);
        }
        assertThat(body(send(delete(path))).path("deleted").asBoolean()).isTrue();
        try (Stream<Path> files = Files.list(Path.of(filesDir))) {
            assertThat(files.count()).isZero();
        }
        assertThat(send(get(path)).getStatus()).isEqualTo(404);
        assertThat(jdbc.sql("SELECT count(*) FROM policy_chunk").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT action FROM policy_audit ORDER BY id").query(String.class).list())
                .containsExactly("uploaded", "published", "reindexed", "withdrawn", "deleted");
    }

    @Test
    void londonAndBerlinGetTheirOwnCarryOverDeadline() throws Exception {
        String id = upload(sample("handbook_v3.0.md"), "h.md").path("id").asString();
        finished(id);
        send(post("/v1/policies/" + id + "/publish").content(DETAILS));

        JsonNode maya = askBody(CARRY);
        assertThat(maya.path("reply").asString()).contains("30 June").doesNotContain("31 March");
        assertThat(maya.path("sources").get(0).path("section").asString()).isEqualTo("4.3.2");

        employee(31, 9, "Berlin", "Part-time", 1, "Aisha");
        JsonNode aisha = askBody(CARRY);
        assertThat(aisha.path("reply").asString()).contains("31 March").doesNotContain("30 June");
        assertThat(aisha.path("sources").get(0).path("section").asString()).isEqualTo("4.3.3");

        employee(40, 11, "Leeds", "Full-time", 4, "Sam"); // another company
        assertThat(askBody(CARRY).path("sources")).isEmpty();

        employee(25, 7, "London", "Full-time", 1, "Maya");
        assertThat(askBody("What is the parking policy?").path("reply").asString()).contains("can't find that");
        assertThat(askBody("What is Jordan's salary?").path("intent").asString()).isEqualTo("refused_topic");
        assertThat(askBody("How many leave days do I have left?").path("reply").asString()).contains("12 days");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Northwind_HR_Policy_Handbook_v3.0.pdf", "Northwind_HR_Policy_Handbook_v3.0.docx"})
    void wordAndPdfAreReadInTheirOwnProcessAndAnswerTheSame(String file) throws Exception {
        String id = upload(sample(file), file).path("id").asString();
        JsonNode ready = finished(id);
        assertThat(ready.path("status").asString()).as(ready.path("failure").asString()).isEqualTo("ready");
        assertThat(ready.path("suggested").path("version").asString()).isEqualTo("3.0");
        List<String> sections = ready.path("sections").valueStream().map(s -> s.path("section").asString("")).toList();
        assertThat(sections).contains("4.3.2", "4.3.3");
        send(post("/v1/policies/" + id + "/publish").content(DETAILS));
        assertThat(askBody(CARRY).path("reply").asString()).contains("30 June");
    }

    @Test
    void anotherCompanysDocumentDoesNotExist() throws Exception {
        String id = finished(upload(sample("handbook_v3.0.md"), "h.md").path("id").asString()).path("id").asString();
        employee(40, 11, "Leeds", "Full-time", 4, "Sam");
        String path = "/v1/policies/" + id;
        assertThat(send(get(path)).getStatus()).isEqualTo(404);
        assertThat(send(delete(path)).getStatus()).isEqualTo(404);
        assertThat(send(post(path + "/reindex")).getStatus()).isEqualTo(404);
        assertThat(send(post(path + "/withdraw")).getStatus()).isEqualTo(404);
        String bluebird = DETAILS.replace("\"company_id\":1", "\"company_id\":4");
        assertThat(send(post(path + "/publish").content(bluebird)).getStatus()).isEqualTo(404);
        assertThat(body(send(get("/v1/policies"))).path("documents")).isEmpty();
    }

    @Test
    void losingThePermissionStopsTheNextRequest() throws Exception {
        assertThat(send(get("/v1/policies")).getStatus()).isEqualTo(200);
        HORILLA.json(PERM + "?perm=employee.add_policy", 400, "");
        assertThat(send(get("/v1/policies")).getStatus()).isEqualTo(403);
    }

    @Test
    void aFileWithNoTextFailsWithAReason() throws Exception {
        String id = upload("# ..\n\n--\n".getBytes(), "empty.md").path("id").asString();
        JsonNode d = finished(id);
        assertThat(d.path("status").asString()).isEqualTo("failed");
        assertThat(d.path("failure").asString()).contains("No readable text");
    }

    @Test
    void aCrashingOrHostileFileEndsWithItsOwnProcess() throws Exception {
        // Valid at upload (it has a PDF header and one page) but broken inside: the reader's process fails, the service does not.
        byte[] bomb;
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new java.io.ByteArrayOutputStream()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.save(out);
            bomb = out.toByteArray();
        }
        String id = upload(bomb, "blank.pdf").path("id").asString();
        JsonNode d = finished(id);
        assertThat(d.path("status").asString()).isEqualTo("failed");
        assertThat(d.path("failure").asString()).isNotBlank();
        assertThat(send(get("/v1/policies/access")).getStatus()).isEqualTo(200); // the service is still up
    }
}
