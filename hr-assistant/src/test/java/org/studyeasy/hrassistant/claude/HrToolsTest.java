package org.studyeasy.hrassistant.claude;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.config.AssistantProperties;
import org.studyeasy.hrassistant.config.HttpClientConfig;
import org.studyeasy.hrassistant.horilla.HorillaClient;
import org.studyeasy.hrassistant.horilla.HorillaData;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeHorilla;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The approved tools on their own: what they return, what they refuse, what their schemas allow. */
class HrToolsTest {

    static final Set<String> IDENTITY_KEYS = Set.of("employee", "employee_id", "employeeid", "employee_name", "user",
            "user_id", "userid", "username", "email", "name", "person", "company", "company_id", "role", "manager",
            "token", "as_user", "on_behalf_of");

    static FakeHorilla horilla;
    static HorillaData data;
    static final CurrentUser MAYA = new CurrentUser(25, "Maya Collins", "employee", Map.of(), "maya-token");

    @BeforeAll
    static void start() {
        horilla = new FakeHorilla();
        var props = new AssistantProperties("x".repeat(32), "jdbc:h2:mem:x", horilla.baseUrl(), "localhost:8000", 2, 30, 4000, 30,
                new AssistantProperties.Claude(true, "k", "m", "low", 1024, 4, 6.5),
                new AssistantProperties.Voice(true, "http://speech:8200", 1_000_000, 30, 20));
        data = new HorillaData(new HorillaClient(new HttpClientConfig().horillaRestClient(props), JsonMapper.builder().build()));
    }

    @AfterAll
    static void stop() {
        horilla.stop();
    }

    @BeforeEach
    void reset() {
        horilla.reset();
        horilla.json("/api/v1/leave/available-leave/", Data.BALANCES);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> dataOf(Map<String, Object> result) {
        return (Map<String, Object>) result.get("data");
    }

    @Test
    void balanceKeepsWholeNumbersWhole() {
        var tools = new HrTools(data, MAYA);
        var rows = (List<Map<String, Object>>) dataOf(tools.getMyLeaveBalance()).get("balances");
        assertThat(rows.get(0)).containsEntry("leave_type", "Annual Leave").containsEntry("available_days", 12L);
        assertThat(tools.used()).containsExactly("get_my_leave_balance");
    }

    @Test
    void planLeaveWorksOutTheArithmeticInCode() {
        var result = dataOf(new HrTools(data, MAYA).planLeave(2, null, 5.0));
        assertThat(result).containsEntry("remaining_after", 10L).containsEntry("meets_minimum", true)
                .containsEntry("most_days_you_can_take_and_keep_minimum", 7L)
                .containsEntry("enough_balance_for_this_leave", true);
        var tooMany = dataOf(new HrTools(data, MAYA).planLeave(9, "annual leave", 5.0));
        assertThat(tooMany).containsEntry("remaining_after", 3L).containsEntry("meets_minimum", false)
                .containsEntry("days_short_of_minimum", 2L);
    }

    @Test
    void planLeaveRefusesBadArguments() {
        for (double days : new double[] {-3, 0, 500}) {
            var result = new HrTools(data, MAYA).planLeave(days, null, null);
            assertThat(result).containsEntry("error", "invalid_arguments");
        }
        assertThat(new HrTools(data, MAYA).planLeave(2, null, -1.0)).containsEntry("error", "invalid_arguments");
        assertThat(horilla.seenOn("available-leave")).isEmpty(); // refused before Horilla was asked
        assertThat(new HrTools(data, MAYA).planLeave(2, "Sabbatical", null)).containsEntry("error", "unknown_leave_type");
    }

    @Test
    void aHorillaRefusalBecomesAnErrorResultNotAnException() {
        horilla.json("/api/v1/leave/available-leave/", 403, "{}");
        var tools = new HrTools(data, MAYA);
        assertThat(tools.getMyLeaveBalance()).containsEntry("error", "not_allowed");
        assertThat(tools.used()).isEmpty();
    }

    @Test
    void theProfileHasNoPayOrContactData() {
        horilla.json("/api/v1/employee/employee-work-information/", Data.MAYA_WORK);
        horilla.json("/api/v1/employee/list/employees/", Data.NAMES);
        var profile = dataOf(new HrTools(data, MAYA).getMyProfile());
        assertThat(profile).containsEntry("job", "Customer Success Specialist").containsEntry("manager", "Jordan Lee");
        assertThat(profile.toString()).doesNotContain("3900", "maya@northwind.example", "+44");
    }

    @Test
    void everyToolActsOnlyForTheSignedInUser() {
        ToolCallback[] callbacks = ToolCallbacks.from(new HrTools(data, MAYA));
        assertThat(callbacks).hasSize(5);
        List<String> names = Stream.of(callbacks).map(c -> c.getToolDefinition().name()).toList();
        assertThat(names).containsExactlyInAnyOrder("get_my_leave_balance", "get_my_leave_requests", "get_my_profile",
                "get_my_attendance", "plan_leave");
        // There is no write, HTTP, SQL or URL tool, and no tool takes a person, company, role or token.
        assertThat(names).allMatch(n -> n.startsWith("get_my_") || n.startsWith("plan_"));
        JsonMapper mapper = JsonMapper.builder().build();
        for (ToolCallback callback : callbacks) {
            JsonNode schema = mapper.readTree(callback.getToolDefinition().inputSchema());
            schema.path("properties").propertyNames()
                    .forEach(key -> assertThat(IDENTITY_KEYS).doesNotContain(key.toLowerCase()));
        }
        JsonNode plan = mapper.readTree(Stream.of(callbacks).filter(c -> c.getToolDefinition().name().equals("plan_leave"))
                .findFirst().orElseThrow().getToolDefinition().inputSchema());
        assertThat(plan.path("properties").propertyNames()).containsExactlyInAnyOrder("daysToTake", "leaveType",
                "minimumRemaining");
    }

    @Test
    void onlyTheClaudePackageTouchesSpringAiOrTheAnthropicSdk() throws IOException {
        // The one exception is the chat memory: it holds messages as Spring AI's own Message type and is a ChatMemory,
        // and imports nothing else of Spring AI (no ChatClient, no model, no Anthropic SDK).
        Path root = Path.of("src/main/java/org/studyeasy/hrassistant");
        try (Stream<Path> files = Files.walk(root)) {
            List<String> importers = files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try {
                    String text = Files.readString(p);
                    return text.contains("import org.springframework.ai.") || text.contains("import com.anthropic.");
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).map(p -> root.relativize(p).toString().replace('\\', '/')).sorted().toList();
            assertThat(importers).containsExactly("claude/ClaudeAssistant.java", "claude/ClaudeNotes.java",
                    "claude/HrTools.java", "claude/PolicyTools.java", "claude/ProposalMaker.java", "claude/ProposalTools.java",
                    "memory/Chat.java", "memory/ChatContext.java",
                    "memory/EmployeeChatMemory.java");
            for (String file : importers.stream().filter(f -> f.startsWith("memory/")).toList()) {
                for (String line : Files.readAllLines(root.resolve(file))) {
                    if (line.startsWith("import org.springframework.ai.")) {
                        assertThat(line).matches("import org\\.springframework\\.ai\\.chat\\.(messages|memory)\\..*");
                    }
                }
            }
        }
    }
}
