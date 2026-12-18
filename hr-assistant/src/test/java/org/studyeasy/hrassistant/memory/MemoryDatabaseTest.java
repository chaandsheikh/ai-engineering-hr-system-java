package org.studyeasy.hrassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.studyeasy.hrassistant.history.Cleanup;
import org.studyeasy.hrassistant.support.Data;
import org.studyeasy.hrassistant.support.FakeTalk;
import org.studyeasy.hrassistant.support.MutableClock;
import org.studyeasy.hrassistant.support.People;
import org.studyeasy.hrassistant.support.PgClaudeApiTest;
import tools.jackson.databind.JsonNode;

/**
 * The chat memory on a real PostgreSQL (pgvector profile): real row locks, a real lock timeout, the real migration.
 * Claude and Horilla are played by fakes. The same rules on H2 are in MemoryApiTest and ConversationsTest.
 */
class MemoryDatabaseTest extends PgClaudeApiTest {

    static final String HINT = "I might want Friday 18 December off, what do you think?";
    static final String NEXT = "Any ideas for a good winter break?";
    static final int MAYA_ID = People.MAYA_ID;
    static final int RAVI_ID = People.RAVI_ID;

    @Autowired
    MutableClock clock;
    @Autowired
    MemoryStore store;
    @Autowired
    Cleanup cleanup;
    @Autowired
    DataSource dataSource;

    @BeforeEach
    void people() {
        clock.real();
        People.signIn(HORILLA);
        claude.play(FakeTalk.play(Map.of()));
        HORILLA.json("/api/v1/leave/available-leave/", Data.BALANCES);
    }

    private JsonNode chat(String token, String question) throws Exception {
        return json.readTree(mvc.perform(post("/v1/chat").header("X-Assistant-Secret", Data.SECRET)
                .header("X-Horilla-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":" + json.writeValueAsString(question) + "}"))
                .andReturn().getResponse().getContentAsString());
    }

    /** What Claude was sent for the question (null if it was not asked). */
    private String say(String token, String question) throws Exception {
        int before = claude.prompts.size();
        chat(token, question);
        settleMemory();
        return claude.prompts.size() > before ? FakeTalk.lastUserText(claude.prompts.get(before)) : null;
    }

    private String column(String column, int employeeId) {
        return jdbc.queryForObject("select " + column + " from chat_memory where horilla_employee_id = ?",
                String.class, employeeId);
    }

    @Test
    void theMigrationCreatedTheTableWithItsLimits() {
        assertThat(jdbc.queryForObject("select count(*) from information_schema.table_constraints "
                + "where table_name = 'chat_memory' and constraint_name in ('ck_chat_memory_state', "
                + "'ck_chat_memory_summary')", Integer.class)).isEqualTo(2);
        store.read(MAYA_ID);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "update chat_memory set state = ? where horilla_employee_id = ?", "x".repeat(2001), MAYA_ID))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(
                "update chat_memory set summary = ? where horilla_employee_id = ?", "x".repeat(601), MAYA_ID))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void twoFirstQuestionsAtOnceMakeOneRowAndBothSucceed() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> reads = java.util.stream.IntStream.range(0, 4)
                    .mapToObj(i -> pool.submit(() -> store.read(RAVI_ID).epoch())).toList();
            for (var f : reads) {
                assertThat(f.get()).isEqualTo(1);
            }
        } finally {
            pool.shutdown();
        }
        assertThat(jdbc.queryForObject("select count(*) from chat_memory where horilla_employee_id = ?",
                Integer.class, RAVI_ID)).isEqualTo(1);
    }

    @Test
    void mayaAndRaviAtTheSameMomentNeverMix() throws Exception {
        claude.notes(said -> "{\"new_facts\":[\"Friday 18 December\"]}");
        Map<String, String> marks = Map.of(People.MAYA, "MAYAMARK", People.RAVI, "RAVIMARK");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Void>> done = marks.entrySet().stream().map(e -> pool.submit((Callable<Void>) () -> {
                for (int i = 0; i < 10; i++) {
                    mvc.perform(post("/v1/chat?conversation_id=1&employee_id=26").header("X-Assistant-Secret", Data.SECRET)
                            .header("X-Horilla-Token", e.getKey()).header("X-Employee-Id", "26")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"" + e.getValue() + " idea number " + i + " for my holiday?\"}"));
                }
                return null;
            })).toList();
            for (Future<Void> f : done) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        settleMemory();
        var first = claude.prompts.stream().filter(p -> p.getInstructions().stream().noneMatch(
                org.springframework.ai.chat.messages.ToolResponseMessage.class::isInstance)).toList();
        assertThat(first).hasSize(20);
        for (var prompt : first) {
            String other = FakeTalk.questionOf(prompt).contains("MAYAMARK") ? "RAVIMARK" : "MAYAMARK";
            assertThat(FakeTalk.lastUserText(prompt)).doesNotContain(other);
        }
        for (var notes : claude.notesPrompts) {
            String text = FakeTalk.lastUserText(notes);
            assertThat(text.contains("MAYAMARK") && text.contains("RAVIMARK")).isFalse();
        }
        assertThat(column("summary", MAYA_ID)).doesNotContain("RAVIMARK");
        assertThat(column("summary", RAVI_ID)).doesNotContain("MAYAMARK");
    }

    @Test
    void twoMessagesAtTheSameMomentKeepBothNotes() throws Exception {
        claude.notesDelay(300);
        claude.notes(said -> "{\"new_facts\":[" + List.of("17", "18").stream().filter(d -> said.contains(d + " December"))
                .map(d -> "\"not " + d + " December\"").reduce((a, b) -> a + "," + b).orElse("") + "]}");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> chat(People.MAYA, "Please remember: not 17 December, right?"));
            var b = pool.submit(() -> chat(People.MAYA, "Please remember: not 18 December, right?"));
            a.get();
            b.get();
        } finally {
            pool.shutdown();
        }
        settleMemory();
        assertThat(column("state", MAYA_ID)).contains("17 December").contains("18 December");
    }

    @Test
    void slowNotesAfterLogoutAndAfterClearChatDoNotBringTheChatBack() throws Exception {
        claude.notes(said -> "{\"new_facts\":[\"Friday 18 December\"]}");
        claude.notesDelay(600);
        for (var request : List.of(post("/v1/conversations/forget"), delete("/v1/conversations/current"))) {
            chat(People.MAYA, HINT);
            Thread.sleep(200);
            mvc.perform(request.header("X-Assistant-Secret", Data.SECRET).header("X-Horilla-Token", People.MAYA))
                    .andExpect(status().isOk());
            settleMemory();
            assertThat(column("state", MAYA_ID)).isEqualTo("{}");
        }
    }

    @Test
    void anAnswerUnderWayAtLogoutIsNotRemembered() throws Exception {
        claude.delay(600);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> waiting = pool.submit(() -> chat(People.MAYA, HINT));
            Thread.sleep(250);
            mvc.perform(post("/v1/conversations/forget").header("X-Assistant-Secret", Data.SECRET)
                    .header("X-Horilla-Token", People.MAYA)).andExpect(status().isOk());
            waiting.get();
        } finally {
            pool.shutdown();
        }
        settleMemory();
        claude.delay(0);
        assertThat(jdbc.queryForObject("select starts_after from chat_memory where horilla_employee_id = ?",
                Long.class, MAYA_ID)).isEqualTo(jdbc.queryForObject("select max(id) from message", Long.class));
        assertThat(say(People.MAYA, NEXT)).isEqualTo(NEXT);
    }

    @Test
    void aQuietChatIsForgottenByTheQuestionAndByTheCleaningWithTheSameSql() throws Exception {
        claude.notes(said -> "{\"new_facts\":[\"Friday 18 December\"]}");
        for (int i = 0; i < 6; i++) {
            say(People.MAYA, HINT);
        }
        assertThat(column("summary", MAYA_ID)).isNotEmpty();
        cleanup.once(false);
        assertThat(column("summary", MAYA_ID)).isNotEmpty(); // not quiet yet
        clock.advance(Duration.ofMinutes(31));
        cleanup.once(false); // no question: the table is emptied by itself
        assertThat(column("state", MAYA_ID)).isEqualTo("{}");
        assertThat(column("summary", MAYA_ID)).isEmpty();
        assertThat(column("epoch", MAYA_ID)).isEqualTo("2");
        assertThat(jdbc.queryForObject("select starts_after from chat_memory where horilla_employee_id = ?",
                Long.class, MAYA_ID)).isEqualTo(jdbc.queryForObject("select max(id) from message", Long.class));
        assertThat(say(People.MAYA, NEXT)).isEqualTo(NEXT);
        assertThat(jdbc.queryForObject("select count(*) from message", Integer.class)).isEqualTo(14);
    }

    @Test
    void messagesAreDeletedByTheirOwnDate() throws Exception {
        say(People.MAYA, HINT);
        jdbc.update("update message set created_at = now() - interval '31 days'");
        say(People.MAYA, NEXT);
        cleanup.once(true);
        assertThat(jdbc.queryForList("select content from message where role = 'user'", String.class))
                .containsExactly(NEXT);
    }

    @Test
    void aLockedRowDoesNotKeepTheAnswerWaiting() throws Exception {
        say(People.MAYA, HINT);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection held = dataSource.getConnection()) {
            held.setAutoCommit(false);
            held.createStatement().execute("select 1 from chat_memory for update"); // another request holds the row
            long started = System.currentTimeMillis();
            JsonNode body = chat(People.MAYA, NEXT);
            long took = System.currentTimeMillis() - started;
            held.rollback();
            assertThat(body.path("reply").asString()).isEqualTo("It is so.");
            assertThat(took).isLessThan(3500);
            // The exchange was answered without the chat, and could not be saved while the row was held.
            assertThat(body.path("history_saved").asBoolean()).isFalse();
        } finally {
            pool.shutdown();
        }
        settleMemory();
    }

    @Test
    void chatsSavedBeforeTheMemoryExistedAreNeverSent() throws Exception {
        jdbc.update("insert into conversation (id, horilla_employee_id, created_at, updated_at) values "
                + "(gen_random_uuid(), ?, now(), now())", MAYA_ID);
        jdbc.update("insert into message (conversation_id, role, content, intent, created_at) "
                + "select id, r, 'from before', 'claude_text', now() from conversation, unnest(array['user', 'assistant']) r");
        assertThat(say(People.MAYA, "Any advice on my holiday plans, please?"))
                .isEqualTo("Any advice on my holiday plans, please?");
        assertThat(jdbc.queryForObject("select count(*) from message", Integer.class)).isEqualTo(4);
    }
}
