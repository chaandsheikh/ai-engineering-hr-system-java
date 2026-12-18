package org.studyeasy.hrassistant.actions;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.MemorySaver;
import org.bsc.langgraph4j.checkpoint.PostgresSaver;
import org.bsc.langgraph4j.serializer.plain_text.jackson.JacksonStateSerializer;
import org.bsc.langgraph4j.state.StateSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.studyeasy.hrassistant.actions.ActionGraph.Run;
import org.studyeasy.hrassistant.actions.ActionStore.Fields;
import org.studyeasy.hrassistant.actions.HorillaLeave.LeaveRequest;
import org.studyeasy.hrassistant.assistant.Replies;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.claude.ProposalMaker;
import org.studyeasy.hrassistant.horilla.HorillaException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The doors into the action graph: a chat message (typed or spoken), a press on a card, and the list of open cards.
 * A yes is accepted here only if it wins one UPDATE in the database: this card, these details, still open, not
 * expired, by the person the card belongs to. Only then is the graph resumed.
 */
@Service
public class ActionService {

    private static final Logger log = LoggerFactory.getLogger(ActionService.class);

    private static final Map<String, List<String>> ANSWERS = Map.of("request", List.of("yes", "no"),
            "cancel", List.of("yes", "no"), "decide", List.of("approve", "reject", "no"));
    private static final int MAX_TEAM_CARDS = 10;
    public static final String NOT_OFFERED = "I can't submit, approve or change anything. "
            + "Please use the Leave page in Horilla.";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    /** outcome: card, question, refused, unavailable, sent, declined, expired, unknown, busy, not_offered. */
    public record Reply(String reply, String outcome, Map<String, Object> card) {
        public Reply(String reply, String outcome) {
            this(reply, outcome, null);
        }
    }

    /** Another run of this thread holds the lease. */
    public static class Busy extends RuntimeException {
        public Busy() {
            super("busy");
        }
    }

    private final ActionStore store;
    private final ActionGraph graphs;
    private final ProposalMaker proposals;
    private final HorillaLeave horilla;
    private final ActionSettings settings;
    private final DataSource dataSource;
    private final Clock clock;
    private final JsonMapper json;
    private CompiledGraph<ActionState> graph;

    public ActionService(ActionStore store, ActionGraph graphs, ProposalMaker proposals, HorillaLeave horilla,
                         ActionSettings settings, DataSource dataSource, Clock clock, JsonMapper json) {
        this.store = store;
        this.graphs = graphs;
        this.proposals = proposals;
        this.horilla = horilla;
        this.settings = settings;
        this.dataSource = dataSource;
        this.clock = clock;
        this.json = json;
    }

    /** Actions need Claude: without a key nothing is offered, no card is shown and no yes counts. */
    public boolean offered() {
        return proposals.enabled();
    }

    /** Built when first needed, so the checkpoint tables are made then, and a test without them never builds it. */
    private synchronized CompiledGraph<ActionState> graph() {
        if (graph == null) {
            try {
                BaseCheckpointSaver saver = "memory".equals(settings.checkpoints()) ? new MemorySaver()
                        : PostgresSaver.builder().datasource(dataSource).createTables(true)
                                .stateSerializer(new JacksonStateSerializer<ActionState>(ActionState::new)).build();
                graph = graphs.build(saver);
            } catch (Exception e) {
                throw new IllegalStateException("the action graph could not be built", e);
            }
        }
        return graph;
    }

    // ---- chat: a message that asks to act, or a short answer to an open card -----------------------

    /** Empty: a question, which keeps its Phase 1 to 5 path. */
    public Optional<Reply> chat(CurrentUser user, String message) {
        Instant now = clock.instant();
        String word = ActionRules.answerWord(message);
        if (word != null) {
            Reply typed = typed(user, word, now);
            if (typed != null) {
                return Optional.of(typed);
            }
        }
        String kind = ActionRules.wantsAction(message);
        return kind == null ? Optional.empty() : Optional.of(start(user, message, kind, now));
    }

    private Reply start(CurrentUser user, String message, String kind, Instant now) {
        for (ActionRow old : store.rows(user.employeeId(), List.of("request", "cancel"), List.of("open"))) {
            finish(user, old, "superseded", now);
        }
        ActionRow row = ActionStore.newRow(kind, user.employeeId(), null);
        store.add(row, now);
        Map<String, Object> state = Map.of("thread_id", row.threadId().toString(), "kind", kind, "actor",
                user.employeeId());
        Reply reply = run(row.threadId(), GraphInput.args(state), new Run(user, now, message, null), false, now);
        if (reply.outcome().equals("question") || reply.outcome().equals("refused")
                || reply.outcome().equals("unavailable")) {
            store.change(row.threadId(), List.of("open"), Map.of("status", "failed"), now);
        }
        return reply;
    }

    /** A typed or spoken answer counts only while a card is open, and only if it is clear which card it answers. */
    private Reply typed(CurrentUser user, String word, Instant now) {
        List<ActionRow> own = withCard(store.rows(user.employeeId(), List.of("request", "cancel"), List.of("open")));
        List<ActionRow> team = withCard(store.rows(user.employeeId(), List.of("decide"), List.of("open")));
        if (own.isEmpty() && team.isEmpty()) {
            return null;
        }
        List<ActionRow> fits = new ArrayList<>();
        if (word.equals("yes")) {
            fits.addAll(own);
        } else if (word.equals("no")) {
            fits.addAll(own);
            fits.addAll(team);
        } else {
            fits.addAll(team);
        }
        if (fits.isEmpty()) {
            return new Reply(word.equals("yes") ? "Approve or reject? Please use the buttons on the card."
                    : "Please use the buttons on your card.", "question");
        }
        if (fits.size() > 1) {
            return new Reply("Which one? You have " + fits.size() + " cards open: please use the buttons on the card "
                    + "you mean.", "question");
        }
        ActionRow row = fits.get(0);
        return press(user, row.threadId(), row.cardId(), row.argsHash(), word);
    }

    private static List<ActionRow> withCard(List<ActionRow> rows) {
        return rows.stream().filter(r -> r.card() != null).toList();
    }

    // ---- a press on a card ----------------------------------------------------------------------

    public Reply press(CurrentUser user, UUID threadId, UUID cardId, String digest, String answer) {
        Instant now = clock.instant();
        if (!offered()) {
            return new Reply(NOT_OFFERED, "refused");
        }
        ActionRow row = store.get(threadId).orElse(null);
        if (row == null) {
            return new Reply("I can't find that card. Nothing was sent.", "refused");
        }
        if (row.actor() != user.employeeId()) {
            store.audit(row, "refused_not_yours", null, user.employeeId(), Fields.none().answer(answer).cardId(cardId),
                    now);
            return new Reply("That card is not yours. Nothing was sent.", "refused");
        }
        if (!store.lease(threadId, now, settings.leaseSeconds())) {
            return new Reply("That card is being sent right now. Nothing more was sent.", "busy");
        }
        try {
            return pressed(user, threadId, cardId, digest, answer, now);
        } finally {
            store.giveBack(threadId);
        }
    }

    private Reply pressed(CurrentUser user, UUID threadId, UUID cardId, String digest, String answer, Instant now) {
        ActionRow row = store.get(threadId).orElseThrow(); // read again, now that we hold the lease
        Run ctx = new Run(user, now, "", null);
        boolean same = cardId.equals(row.cardId()) && digest.equals(row.argsHash());
        if (!ANSWERS.get(row.kind()).contains(answer)) {
            store.audit(row, "refused_answer", null, null, Fields.none().answer(answer).cardId(cardId), now);
            return refused(user, "That answer does not fit this card. Nothing was sent.", now);
        }
        if ("open".equals(row.status()) && row.cardId() != null) {
            if (!same) {
                store.audit(row, "refused_changed", null, null, Fields.none().answer(answer).cardId(cardId)
                        .hash(digest.substring(0, Math.min(64, digest.length()))), now);
                return new Reply("That yes was for other details, so nothing was sent. Please check this card.",
                        "refused", cardOf(row));
            }
            if (!row.cardExpiresAt().isAfter(now)) {
                store.audit(row, "refused_expired", null, null,
                        Fields.none().answer(answer).cardId(cardId).hash(digest), now);
                if ("decide".equals(row.kind())) {
                    ctx = ctx.withTarget(target(user, row));
                    if (ctx.target() == null) {
                        return resume(row, Map.of("answer", "gone"), ctx, now);
                    }
                }
                Reply again = resume(row, Map.of("answer", "expired"), ctx, now);
                if (again.card() != null) {
                    return new Reply("That card had expired, so nothing was sent. Here is a new one: please check it "
                            + "again.", "expired", again.card());
                }
                return again;
            }
            if (answer.equals("no")) {
                return resume(row, Map.of("answer", "no"), ctx, now);
            }
            if (!store.claim(threadId, cardId, digest, now)) {
                store.audit(row, "refused_used", null, null, Fields.none().answer(answer).cardId(cardId), now);
                return refused(user, "That card was already used.", now);
            }
            return resume(row, yesFrom(user, cardId, digest, answer), ctx, now);
        }
        if (("confirmed".equals(row.status()) || "sending".equals(row.status())) && same && !answer.equals("no")) {
            // An earlier try did not finish (Horilla's answer was lost, or the process stopped): run the step
            // again. It looks for its own request key before it writes. If the yes was claimed but never reached
            // the graph (it still waits before "confirm"), this click is that yes: the same person, the same card.
            if (pausedBeforeConfirm(threadId)) {
                return resume(row, yesFrom(user, cardId, digest, answer), ctx, now);
            }
            return run(threadId, GraphInput.resume(), ctx, true, now);
        }
        store.audit(row, "refused_used", null, null, Fields.none().answer(answer).cardId(cardId), now);
        return refused(user, "That card was already used, so nothing more was sent.", now);
    }

    private static Map<String, Object> yesFrom(CurrentUser user, UUID cardId, String digest, String answer) {
        Map<String, Object> yes = new LinkedHashMap<>();
        yes.put("answer", answer);
        yes.put("answer_card_id", cardId.toString());
        yes.put("answer_hash", digest);
        yes.put("answer_by", user.employeeId());
        return yes;
    }

    private boolean pausedBeforeConfirm(UUID thread) {
        try {
            return ActionGraph.CONFIRM.equals(graph().getState(RunnableConfig.builder().threadId(thread.toString()).build())
                    .nextNodeId());
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---- the cards a person has open --------------------------------------------------------------

    public List<Map<String, Object>> cards(CurrentUser user) {
        Instant now = clock.instant();
        if (!offered()) {
            return List.of();
        }
        settle(user, now);
        List<Map<String, Object>> shown = new ArrayList<>();
        for (ActionRow row : withCard(store.rows(user.employeeId(), List.of("request", "cancel"), List.of("open")))) {
            shown.add(cardOf(row));
        }
        List<LeaveRequest> team;
        try {
            team = horilla.teamWaiting(user.token());
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            team = List.of(); // not a manager: Horilla lists nobody
        }
        Map<Integer, ActionRow> live = new LinkedHashMap<>();
        for (ActionRow row : store.rows(user.employeeId(), List.of("decide"), ActionStore.LIVE)) {
            live.put(row.horillaRequestId(), row);
        }
        for (LeaveRequest target : team.stream().limit(MAX_TEAM_CARDS).toList()) {
            if (target.employeeId() == null || target.employeeId() == user.employeeId()) {
                continue; // never a card for one's own request
            }
            ActionRow row = live.remove(target.id());
            if (row != null && "open".equals(row.status()) && row.card() != null
                    && row.argsHash().equals(ActionRules.argsHash("decide", user.employeeId(), target.details()))) {
                shown.add(cardOf(row));
                continue;
            }
            if (row != null && "open".equals(row.status())) {
                finish(user, row, "gone", now);
            } else if (row != null) {
                continue; // being sent right now
            }
            Map<String, Object> card = startDecide(user, target, now);
            if (card != null) {
                shown.add(card);
            }
        }
        for (ActionRow row : live.values()) { // no longer waiting in Horilla
            if ("open".equals(row.status())) {
                finish(user, row, "gone", now);
            }
        }
        return shown;
    }

    private Map<String, Object> startDecide(CurrentUser user, LeaveRequest target, Instant now) {
        ActionRow row = ActionStore.newRow("decide", user.employeeId(), target.id());
        if (!store.add(row, now)) {
            return null; // opened in another tab at the same moment
        }
        Map<String, Object> state = Map.of("thread_id", row.threadId().toString(), "kind", "decide", "actor",
                user.employeeId());
        return run(row.threadId(), GraphInput.args(state), new Run(user, now, "", target), false, now).card();
    }

    /** Requests decided in Horilla's own pages: bring their threads to the end. */
    private void settle(CurrentUser user, Instant now) {
        List<ActionRow> waiting = store.rows(user.employeeId(), List.of("request"), List.of("waiting"));
        if (waiting.isEmpty()) {
            return;
        }
        Map<Integer, String> mine = new LinkedHashMap<>();
        horilla.myRequests(user.token()).forEach(r -> mine.put(r.id(), r.status()));
        for (ActionRow row : waiting) {
            String status = mine.getOrDefault(row.horillaRequestId(), "withdrawn");
            if (!status.equals("requested")) {
                tellWaiting(user, row.horillaRequestId(), status.equals("cancelled") ? "withdrawn" : status, now);
            }
        }
    }

    private void tellWaiting(CurrentUser user, int requestId, String status, Instant now) {
        for (ActionRow row : store.waitingFor(requestId)) {
            try {
                run(row.threadId(), GraphInput.resume(Map.of("status", status)), new Run(user, now, "", null), false, now);
            } catch (Busy e) {
                log.info("action thread busy thread={}", row.threadId());
            }
        }
    }

    /** Ends a thread that nobody will answer: superseded by a new request, or the request is gone in Horilla. */
    private void finish(CurrentUser user, ActionRow row, String why, Instant now) {
        if (row.card() == null) { // it never got as far as a card: there is nothing paused to resume
            // Only if nobody is building it right now (another tab opening the panel holds its lease).
            if (store.lease(row.threadId(), now, settings.leaseSeconds())) {
                try {
                    store.change(row.threadId(), List.of("open"), Map.of("status", "failed"), now);
                } finally {
                    store.giveBack(row.threadId());
                }
            }
            return;
        }
        try {
            run(row.threadId(), GraphInput.resume(Map.of("answer", why)), new Run(user, now, "", null), false, now);
        } catch (Busy e) {
            log.info("action thread busy thread={}", row.threadId());
        }
    }

    private LeaveRequest target(CurrentUser user, ActionRow row) {
        try {
            return horilla.teamWaiting(user.token()).stream().filter(t -> row.horillaRequestId() != null
                    && t.id() == row.horillaRequestId()).findFirst().orElse(null);
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            return null;
        }
    }

    // ---- running the graph ------------------------------------------------------------------------

    private Reply resume(ActionRow row, Map<String, Object> value, Run ctx, Instant now) {
        return run(row.threadId(), GraphInput.resume(value), ctx, true, now);
    }

    private Reply run(UUID thread, GraphInput input, Run ctx, boolean leased, Instant now) {
        if (!leased && !store.lease(thread, now, settings.leaseSeconds())) {
            throw new Busy();
        }
        RunnableConfig config = RunnableConfig.builder().threadId(thread.toString()).addMetadata(ActionGraph.RUN, ctx)
                .build();
        StateSnapshot<ActionState> result;
        try {
            CompiledGraph<ActionState> g = graph();
            for (var ignored : g.stream(input, config)) {
                // the flow runs until its next pause or its end
            }
            result = g.getState(config);
        } catch (RuntimeException e) {
            Throwable cause = e;
            while (cause != null && !(cause instanceof ActionGraph.SendUnknown || cause instanceof ActionGraph.StillSending
                    || cause instanceof HorillaException)) {
                cause = cause.getCause();
            }
            if (cause instanceof ActionGraph.SendUnknown) {
                return new Reply("Horilla did not confirm in time. Click Confirm again to check: it will never be sent "
                        + "twice.", "unknown");
            }
            if (cause instanceof ActionGraph.StillSending) {
                return new Reply("That card is being sent right now.", "busy");
            }
            if (cause instanceof HorillaException horillaError) {
                throw horillaError;
            }
            throw new IllegalStateException("the action flow stopped: " + e.getClass().getSimpleName(), e);
        } finally {
            if (!leased) {
                store.giveBack(thread);
            }
        }
        Reply reply = reply(thread, result);
        ActionState state = result.state();
        log.info("action thread={} kind={} outcome={}", thread, state.text("kind"), reply.outcome());
        if (reply.outcome().equals("sent") && (state.text("kind").equals("cancel") || state.text("kind").equals("decide"))) {
            String status = state.text("decision").isEmpty() ? "withdrawn" : state.text("decision");
            tellWaiting(ctx.user(), state.number("horilla_request_id"), status, now);
        }
        return reply;
    }

    private Reply refused(CurrentUser user, String text, Instant now) {
        List<ActionRow> own = withCard(store.rows(user.employeeId(), List.of("request", "cancel"), List.of("open")));
        return new Reply(text + (own.isEmpty() ? "" : " Here is your open card."), "refused",
                own.isEmpty() ? null : cardOf(own.get(own.size() - 1)));
    }

    private Reply reply(UUID thread, StateSnapshot<ActionState> result) {
        if (ActionGraph.CONFIRM.equals(result.nextNodeId())) {
            Map<String, Object> card = cardOf(store.get(thread).orElseThrow());
            return new Reply(cardText(card), "card", card);
        }
        String reply = result.state().text("reply");
        String outcome = result.state().text("outcome");
        return new Reply(reply.isEmpty() ? "OK." : reply, outcome.isEmpty() ? "refused" : outcome);
    }

    private Map<String, Object> cardOf(ActionRow row) {
        return json.readValue(row.card(), MAP);
    }

    /** What the panel says, and the voice reads, above the card. */
    @SuppressWarnings("unchecked")
    static String cardText(Map<String, Object> card) {
        Map<String, String> lines = new LinkedHashMap<>();
        for (List<String> line : (List<List<String>>) card.get("lines")) {
            lines.put(line.get(0), line.get(1));
        }
        return switch ((String) card.get("kind")) {
            case "decide" -> lines.get("Employee") + " asks for " + lines.get("Working days") + " days of "
                    + lines.get("Leave type") + ", " + lines.get("Dates") + ". Approve or reject?";
            case "cancel" -> "Cancel your " + lines.get("Leave type") + " request for " + lines.get("Dates")
                    + "? Say yes or click Confirm.";
            default -> "Please check: " + lines.get("Leave type") + ", " + lines.get("Dates") + ", "
                    + lines.get("Working days") + " working days, balance " + lines.get("Balance")
                    + ". Say yes or click Confirm to send it to Horilla.";
        };
    }

    /** Used by the controller when it is asked without Claude. */
    static Reply notOffered() {
        return new Reply(Replies.READ_ONLY, "not_offered");
    }
}
