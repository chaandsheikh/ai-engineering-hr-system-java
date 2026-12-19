package org.studyeasy.hrassistant.actions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.studyeasy.hrassistant.actions.ActionService.Reply;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.claude.ProposalMaker;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeTalk;
import org.studyeasy.hrassistant.support.LeaveHorilla;
import org.studyeasy.hrassistant.support.MutableClock;
import org.studyeasy.hrassistant.support.People;
import org.studyeasy.hrassistant.support.PgClaudeApiTest;
import org.studyeasy.hrassistant.support.ScriptedChatModel;
import tools.jackson.databind.JsonNode;

/**
 * Phase 6 on a real PostgreSQL (pgvector profile): the pauses are saved by LangGraph4j's PostgreSQL saver, the audit is
 * made append-only by a trigger, one live manager card per request by a partial index, and a yes wins one real UPDATE
 * under real concurrency. A "restart" is a second ActionService with nothing in memory, on the same database. The same
 * rules on H2 and in-memory checkpoints are in ActionsTest.
 */
class ActionsDatabaseTest extends PgClaudeApiTest {

    static final String REQUEST = "I need 21 and 22 December off";
    static final CurrentUser JORDAN = new CurrentUser(24, "Jordan Lee", "manager", Map.of(), People.JORDAN);

    private final LeaveHorilla leave = new LeaveHorilla();

    @Autowired
    MutableClock clock;
    @Autowired
    ActionStore store;
    @Autowired
    ActionGraph graphs;
    @Autowired
    ProposalMaker proposals;
    @Autowired
    HorillaLeave horilla;
    @Autowired
    ActionSettings settings;
    @Autowired
    DataSource dataSource;

    @BeforeEach
    void world() {
        leave.reset();
        HORILLA.respondWith(leave);
        clock.on("2026-12-14");
        jdbc.execute("alter table action_audit disable trigger user");
        jdbc.update("delete from action_audit");
        jdbc.execute("alter table action_audit enable trigger user");
        jdbc.update("delete from action_request");
        if (jdbc.queryForObject("select to_regclass('lg4jthread') is not null", Boolean.class)) {
            jdbc.execute("truncate lg4jcheckpoint, lg4jthread cascade");
        }
        Function<Prompt, ChatResponse> usual = FakeTalk.play(Map.of());
        claude.play(prompt -> {
            if (!prompt.getSystemMessage().getText().startsWith("You turn an employee's request")) {
                return usual.apply(prompt);
            }
            String said = FakeTalk.lastUserText(prompt);
            return ScriptedChatModel.toolCall("propose_leave_request", said.endsWith(REQUEST)
                    ? "{\"start_date\":\"2026-12-21\",\"end_date\":\"2026-12-22\",\"reason\":\"my sister's wedding\"}"
                    : "{\"start_date\":\"2026-12-23\"}").apply(prompt);
        });
    }

    // ---- helpers ----------------------------------------------------------------------------------

    JsonNode chat(String token, String message) throws Exception {
        return json.readTree(mvc.perform(post("/v1/chat").header("X-Assistant-Secret", Data.SECRET)
                .header("X-Horilla-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":" + json.writeValueAsString(message) + "}")).andReturn().getResponse()
                .getContentAsString());
    }

    JsonNode cards(String token) throws Exception {
        return json.readTree(mvc.perform(get("/v1/actions/cards").header("X-Assistant-Secret", Data.SECRET)
                .header("X-Horilla-Token", token)).andReturn().getResponse().getContentAsString()).path("cards");
    }

    JsonNode press(String token, JsonNode card, String answer) throws Exception {
        return json.readTree(mvc.perform(post("/v1/actions/" + card.path("thread_id").asString())
                .header("X-Assistant-Secret", Data.SECRET).header("X-Horilla-Token", token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"card_id\":\"" + card.path("card_id").asString()
                        + "\",\"hash\":\"" + card.path("hash").asString() + "\",\"answer\":\"" + answer + "\"}"))
                .andReturn().getResponse().getContentAsString());
    }

    /** Maya asks and says yes: her request is in Horilla, waiting for Jordan. */
    JsonNode confirmed() throws Exception {
        JsonNode card = chat(People.MAYA, REQUEST).path("card");
        assertThat(press(People.MAYA, card, "yes").path("outcome").asString()).isEqualTo("sent");
        return card;
    }

    /** The assistant stopped and started again: nothing in memory, the same database. */
    ActionService restarted() {
        return new ActionService(store, graphs, proposals, horilla, settings, dataSource, clock, json);
    }

    List<String> audit(String thread) {
        return jdbc.queryForList("select step || case when answer is null then '' else ':' || answer end from action_audit "
                + "where thread_id = ? order by id", String.class, UUID.fromString(thread));
    }

    // ---- the flow on PostgreSQL ----------------------------------------------------------------------

    @Test
    void theFullFlowOnPostgresqlAsksConfirmsApprovesAndAuditsEveryStep() throws Exception {
        JsonNode card = chat(People.MAYA, REQUEST).path("card");
        assertThat(leave.requests).isEmpty(); // nothing in Horilla before her yes
        assertThat(press(People.MAYA, card, "yes").path("outcome").asString()).isEqualTo("sent");
        assertThat(leave.requestsOf(LeaveHorilla.MAYA)).hasSize(1);
        JsonNode manager = cards(People.JORDAN).get(0);
        assertThat(press(People.JORDAN, manager, "approve").path("outcome").asString()).isEqualTo("sent");
        assertThat(leave.balanceOf(LeaveHorilla.MAYA, 8)).isEqualTo(10.0);
        assertThat(audit(card.path("thread_id").asString())).containsExactly("proposed", "card_shown", "confirmed:yes",
                "sending", "sent", "waiting", "approved", "recorded");
        assertThat(audit(manager.path("thread_id").asString())).containsExactly("proposed", "card_shown",
                "confirmed:approve", "sending", "sent", "recorded");
    }

    @Test
    void check3ADoubleClickWinsOneUpdateUnderRealConcurrency() throws Exception {
        JsonNode card = chat(People.MAYA, REQUEST).path("card");
        ExecutorService pool = Executors.newFixedThreadPool(6);
        long sent = 0;
        try {
            List<Future<JsonNode>> answers = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                answers.add(pool.submit(() -> press(People.MAYA, card, "yes")));
            }
            for (Future<JsonNode> a : answers) {
                sent += a.get().path("outcome").asString().equals("sent") ? 1 : 0;
            }
        } finally {
            pool.shutdown();
        }
        assertThat(sent).isEqualTo(1);
        assertThat(leave.writesTo("POST")).hasSize(1);
        assertThat(leave.requestsOf(LeaveHorilla.MAYA)).hasSize(1);
        assertThat(jdbc.queryForObject("select count(*) from action_audit where step = 'sent'", Integer.class)).isEqualTo(1);
    }

    @Test
    void check3AClaimCanBeWonOnceAndOnlyForTheCardAndHashAndBeforeItExpires() throws Exception {
        JsonNode card = chat(People.MAYA, REQUEST).path("card");
        UUID thread = UUID.fromString(card.path("thread_id").asString());
        UUID cardId = UUID.fromString(card.path("card_id").asString());
        String hash = card.path("hash").asString();
        var now = clock.instant();
        assertThat(store.claim(thread, UUID.randomUUID(), hash, now)).isFalse();
        assertThat(store.claim(thread, cardId, "0".repeat(64), now)).isFalse();
        assertThat(store.claim(thread, cardId, hash, now.plus(Duration.ofMinutes(11)))).isFalse();
        assertThat(store.claim(thread, cardId, hash, now)).isTrue();
        assertThat(store.claim(thread, cardId, hash, now)).isFalse();
    }

    @Test
    void onlyOneLiveManagerCardPerRequestAndManager() throws Exception {
        confirmed();
        ActionRow first = ActionStore.newRow("decide", 24, 101);
        ActionRow second = ActionStore.newRow("decide", 24, 101);
        assertThat(store.add(first, clock.instant())).isTrue();
        assertThat(store.add(second, clock.instant())).isFalse(); // a second tab, at the same moment
        // ... until the first is finished: then a new card for that request is allowed again.
        store.change(first.threadId(), Map.of("status", "failed"), clock.instant());
        assertThat(store.add(ActionStore.newRow("decide", 24, 101), clock.instant())).isTrue();
    }

    @Test
    void twoTabsOpeningTheManagersPanelAtOnceMakeOneLiveCardAndNoError() throws Exception {
        confirmed();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<Map<String, Object>>>> tabs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                tabs.add(pool.submit(() -> restarted().cards(JORDAN))); // two processes, as it were
            }
            for (var tab : tabs) {
                assertThat(tab.get().size()).isLessThanOrEqualTo(1); // a card, or none yet: never an error
            }
        } finally {
            pool.shutdown();
        }
        assertThat(jdbc.queryForObject("select count(*) from action_request where kind = 'decide' "
                + "and status in ('open', 'confirmed', 'sending')", Integer.class)).isEqualTo(1);
        assertThat(cards(People.JORDAN)).hasSize(1); // and the next time the panel opens, there it is
    }

    // ---- 5. restart --------------------------------------------------------------------------------

    @Test
    void check5ARestartWhileACardWaitsForJordanLosesNothing() throws Exception {
        JsonNode request = confirmed();
        JsonNode manager = cards(People.JORDAN).get(0);
        // The assistant stops and starts again: a new service, a new graph, a new saver, nothing in memory.
        ActionService after = restarted();
        Reply reply = after.press(JORDAN, UUID.fromString(manager.path("thread_id").asString()),
                UUID.fromString(manager.path("card_id").asString()), manager.path("hash").asString(), "approve");
        assertThat(reply.outcome()).isEqualTo("sent");
        assertThat(leave.balanceOf(LeaveHorilla.MAYA, 8)).isEqualTo(10.0);
        assertThat(audit(request.path("thread_id").asString())).endsWith("approved", "recorded");
    }

    @Test
    void check5AManagerDecidesDaysAfterTheEmployeeSaidYes() throws Exception {
        JsonNode request = confirmed();
        String thread = request.path("thread_id").asString();
        // Five days on: the checkpoints are five days old, the old cards have long expired, the assistant has restarted.
        jdbc.update("update lg4jcheckpoint set saved_at = saved_at - interval '5 days'");
        clock.advance(Duration.ofDays(5));
        ActionService after = restarted();
        List<Map<String, Object>> shown = after.cards(JORDAN);
        assertThat(shown).hasSize(1);
        Map<String, Object> card = shown.get(0);
        Reply reply = after.press(JORDAN, UUID.fromString((String) card.get("thread_id")),
                UUID.fromString((String) card.get("card_id")), (String) card.get("hash"), "approve");
        assertThat(reply.outcome()).isEqualTo("sent");
        assertThat(leave.requestsOf(LeaveHorilla.MAYA).get(0).status).isEqualTo("approved");
        assertThat(audit(thread)).endsWith("waiting", "approved", "recorded");
    }

    @Test
    void check5ARestartBetweenTheCardAndTheYesLosesNothingEither() throws Exception {
        JsonNode card = chat(People.MAYA, REQUEST).path("card");
        ActionService after = restarted();
        Reply reply = after.press(new CurrentUser(25, "Maya Collins", "employee", Map.of(), People.MAYA),
                UUID.fromString(card.path("thread_id").asString()), UUID.fromString(card.path("card_id").asString()),
                card.path("hash").asString(), "yes");
        assertThat(reply.outcome()).isEqualTo("sent");
        assertThat(leave.requestsOf(LeaveHorilla.MAYA)).hasSize(1);
    }

    // ---- 7. the audit, and what is never saved ---------------------------------------------------------

    @Test
    void check7TheAuditCannotBeChangedNotEvenByItsOwner() throws Exception {
        confirmed();
        for (String sql : List.of("update action_audit set step = 'x'", "delete from action_audit", "truncate action_audit")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).as(sql).hasMessageContaining("append-only");
        }
        assertThat(jdbc.queryForObject("select count(*) from action_audit", Integer.class)).isGreaterThan(5);
    }

    @Test
    void check7TheCheckpointsAndTheAuditHoldNoTokenAndNoWordsOfTheMessage() throws Exception {
        JsonNode request = confirmed();
        press(People.JORDAN, cards(People.JORDAN).get(0), "approve");
        String checkpoints = jdbc.queryForObject("select string_agg(state_data, ' ') from lg4jcheckpoint", String.class);
        String threads = jdbc.queryForObject("select string_agg(thread_name, ' ') from lg4jthread", String.class);
        String audit = jdbc.queryForObject("select string_agg(t::text, ' ') from action_audit t", String.class);
        assertThat(checkpoints).contains("thread_id", "kind"); // there is something to look at
        for (String saved : List.of(checkpoints, threads, audit)) {
            assertThat(saved).doesNotContain("maya-token", "jordan-token", "need 21 and 22", REQUEST, "wedding");
        }
        // The ledger keeps what is sent (the reason is the employee's own), the checkpoints and the audit do not.
        assertThat(jdbc.queryForObject("select args from action_request where thread_id = ?", String.class,
                UUID.fromString(request.path("thread_id").asString()))).contains("wedding");
    }

    @Test
    void theCheckpointsAreSavedAfterEveryStepAndThePausesAreWhereTheyShouldBe() throws Exception {
        JsonNode request = chat(People.MAYA, REQUEST).path("card");
        String thread = request.path("thread_id").asString();
        assertThat(jdbc.queryForList("select node_id || '>' || coalesce(next_node_id, '') from lg4jcheckpoint c "
                + "join lg4jthread t on t.thread_id = c.thread_id where t.thread_name = ? order by c.saved_at", String.class, thread))
                .endsWith("check>confirm"); // paused before confirm, waiting for the yes
        press(People.MAYA, request, "yes");
        assertThat(jdbc.queryForList("select node_id || '>' || coalesce(next_node_id, '') from lg4jcheckpoint c "
                + "join lg4jthread t on t.thread_id = c.thread_id where t.thread_name = ? order by c.saved_at", String.class, thread))
                .endsWith("send>wait_for_manager"); // paused before the manager's decision
    }
}
