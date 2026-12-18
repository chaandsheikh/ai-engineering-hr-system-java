package org.studyeasy.hrassistant.actions;

import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeActionWithConfig.node_async;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.springframework.stereotype.Component;
import org.studyeasy.hrassistant.actions.ActionStore.Fields;
import org.studyeasy.hrassistant.actions.HorillaLeave.Balance;
import org.studyeasy.hrassistant.actions.HorillaLeave.LeaveRequest;
import org.studyeasy.hrassistant.actions.HorillaLeave.Result;
import org.studyeasy.hrassistant.claude.ProposalMaker.Asked;
import org.studyeasy.hrassistant.claude.ProposalMaker.Unavailable;
import org.studyeasy.hrassistant.claude.ProposalTools.BadProposal;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.claude.ProposalMaker;
import org.studyeasy.hrassistant.horilla.HorillaException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The action graph (docs/ACTIONS.md, section 2):
 *
 * <pre>
 *   understand -> check -> [pause] confirm -> send -> [pause] wait_for_manager -> record
 *                    ^                  | expired
 *                    +------------------+
 * </pre>
 *
 * One thread per action. The two pauses are LangGraph4j's {@code interruptBefore}: the flow stops, its state is
 * saved by the checkpointer, and a person's answer starts it again, possibly days later and in another process.
 * A node that failed starts again from its own start. So every write after a pause is safe to run twice: audit rows
 * carry a fixed key, a status only moves through a conditional UPDATE, and the send looks for its own request key
 * before it writes. Safety never depends on the graph: the claim, the lease and the hash are in {@link ActionStore}
 * and {@link ActionService}, before the graph is resumed.
 */
@Component
public class ActionGraph {

    public static final String UNDERSTAND = "understand";
    public static final String CHECK = "check";
    public static final String CONFIRM = "confirm";
    public static final String SEND = "send";
    public static final String WAIT = "wait_for_manager";
    public static final String RECORD = "record";
    private static final String END = "end";
    static final String RUN = "run";

    /** Horilla may have stored the write but did not answer. The ledger stays at "sending"; the next try looks first. */
    public static class SendUnknown extends RuntimeException {
        public SendUnknown() {
            super("horilla did not answer");
        }
    }

    public static class StillSending extends RuntimeException {
        public StillSending(String status) {
            super("status " + status);
        }
    }

    /** Per run, never saved: who acts now (with the token), when, the sentence, a manager's row. */
    public record Run(CurrentUser user, Instant now, String message, LeaveRequest target) {
        public Run withTarget(LeaveRequest t) {
            return new Run(user, now, message, t);
        }
    }

    private static final Map<String, String> HORILLA_SAYS = new LinkedHashMap<>();

    static {
        HORILLA_SAYS.put("already a leave request", "You already have a leave request on those dates.");
        HORILLA_SAYS.put("enough leave days", "Horilla says the balance is not enough for this.");
        HORILLA_SAYS.put("past dates", "Horilla does not accept past dates.");
        HORILLA_SAYS.put("own request", "Nobody may approve or reject their own leave request.");
    }

    private static final String ASK_DATES = "Which dates would you like off?";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx");

    private final ActionStore store;
    private final HorillaLeave horilla;
    private final ProposalMaker proposals;
    private final JsonMapper json;
    private final ActionSettings settings;

    public ActionGraph(ActionStore store, HorillaLeave horilla, ProposalMaker proposals, JsonMapper json,
                       ActionSettings settings) {
        this.store = store;
        this.horilla = horilla;
        this.proposals = proposals;
        this.json = json;
        this.settings = settings;
    }

    public CompiledGraph<ActionState> build(BaseCheckpointSaver saver) throws GraphStateException {
        var g = new StateGraph<>(ActionState::new);
        g.addNode(UNDERSTAND, node_async(this::understand));
        g.addNode(CHECK, node_async(this::check));
        g.addNode(CONFIRM, node_async(this::confirm));
        g.addNode(SEND, node_async(this::send));
        g.addNode(WAIT, node_async(this::waitForManager));
        g.addNode(RECORD, node_async(this::record));
        g.addEdge(StateGraph.START, UNDERSTAND);
        g.addConditionalEdges(UNDERSTAND, edge_async(s -> s.text("go")), Map.of(CHECK, CHECK, END, StateGraph.END));
        g.addConditionalEdges(CHECK, edge_async(s -> s.text("go")), Map.of(CONFIRM, CONFIRM, END, StateGraph.END));
        g.addConditionalEdges(CONFIRM, edge_async(s -> s.text("go")), Map.of(CHECK, CHECK, SEND, SEND, RECORD, RECORD));
        g.addConditionalEdges(SEND, edge_async(s -> s.text("go")), Map.of(WAIT, WAIT, RECORD, RECORD));
        g.addEdge(WAIT, RECORD);
        g.addEdge(RECORD, StateGraph.END);
        // The two pauses: the person's answer, and the manager's decision. A finished thread is not released: its last
        // checkpoint stays, so that a late resume of it changes nothing (a released thread would start again from the top).
        return g.compile(CompileConfig.builder().checkpointSaver(saver).interruptBefore(CONFIRM, WAIT)
                .releaseThread(false).build());
    }

    // ---- nodes ----------------------------------------------------------------------------------

    private Map<String, Object> understand(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        if ("decide".equals(state.text("kind"))) {
            audit(row, run, "proposed", "proposed", Fields.none());
            return go(CHECK);
        }
        Proposal proposal;
        try {
            proposal = proposals.propose(run.message(), today(run));
        } catch (BadProposal e) {
            audit(row, run, "not_understood", "not_understood", Fields.none());
            return end("question", "Which dates would you like off? For example: 21 and 22 December.");
        } catch (Unavailable e) {
            audit(row, run, "not_understood", "not_understood", Fields.none().detail("claude"));
            return end("unavailable", "I can't read leave requests right now. Please try again in a minute, "
                    + "or use the Leave page in Horilla.");
        } catch (Asked e) {
            audit(row, run, "not_understood", "not_understood", Fields.none());
            return end("question", e.getMessage());
        }
        if (!proposal.kind().equals(state.text("kind"))) {
            audit(row, run, "not_understood", "not_understood", Fields.none());
            return end("question", "Do you want to ask for leave, or cancel a request?");
        }
        audit(row, run, "proposed", "proposed", Fields.none());
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("leave_type", proposal.leaveType());
        args.put("start_date", proposal.startDate().toString());
        args.put("end_date", proposal.endDate().toString());
        args.put("reason", proposal.reason());
        store.change(row.threadId(), Map.of("args", write(args)), run.now());
        return go(CHECK);
    }

    /** Our code checks the proposal and shows the card. Nothing has been sent. */
    private Map<String, Object> check(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        String kind = state.text("kind");
        int actor = state.number("actor");
        Map<String, Object> proposal = read(row.args());
        Checked checked;
        try {
            checked = switch (kind) {
                case "request" -> checkRequest(run, proposal);
                case "cancel" -> checkCancel(run, proposal);
                default -> checkDecide(run, actor);
            };
        } catch (HorillaException.NotAllowed | HorillaException.NotFound e) {
            checked = Checked.refused("Horilla does not let you do that.");
        }
        if (checked.problem() != null) {
            audit(row, run, "refused", "refused", Fields.none().detail("checks"));
            store.change(row.threadId(), Map.of("status", "failed"), run.now());
            return end("refused", checked.problem());
        }
        String digest = ActionRules.argsHash(kind, actor, checked.args());
        UUID cardId = UUID.randomUUID();
        Instant expires = run.now().plusSeconds(settings.cardMinutes() * 60L);
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("thread_id", row.threadId().toString());
        card.put("card_id", cardId.toString());
        card.put("hash", digest);
        card.put("kind", kind);
        card.put("title", switch (kind) {
            case "request" -> "Leave request";
            case "cancel" -> "Cancel a leave request";
            default -> "Leave request to decide";
        });
        card.put("lines", checked.lines());
        card.put("buttons", "decide".equals(kind) ? List.of("approve", "reject") : List.of("confirm", "cancel"));
        card.put("expires_at", STAMP.format(expires.atOffset(ZoneOffset.UTC)));
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("args", write(checked.args()));
        changes.put("args_hash", digest);
        changes.put("card_id", cardId);
        changes.put("card", write(card));
        changes.put("card_expires_at", expires);
        changes.put("status", "open");
        changes.put("horilla_request_id", checked.args().get("request_id"));
        store.change(row.threadId(), changes, run.now());
        // The audit keeps the card without the reason, which is the employee's own words.
        Map<String, Object> audited = new LinkedHashMap<>(card);
        audited.put("lines", checked.lines().stream().filter(l -> !"Reason".equals(l.get(0))).toList());
        audit(row, run, "card_shown", "card_shown:" + cardId,
                Fields.none().hash(digest).cardId(cardId).card(write(audited)));
        return Map.of("go", CONFIRM, "hash", digest);
    }

    /** The first pause is over: the person's answer to this exact card. */
    private Map<String, Object> confirm(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        String said = state.text("answer");
        UUID cardId = row.cardId();
        if ("expired".equals(said)) {
            return go(CHECK);
        }
        if ("no".equals(said) || "superseded".equals(said) || "gone".equals(said)) {
            String step = switch (said) {
                case "no" -> "declined";
                case "superseded" -> "superseded";
                default -> "no_longer_waiting";
            };
            audit(row, run, step, step + ":" + cardId,
                    Fields.none().answer(said).cardId(cardId).hash(state.text("hash")));
            store.change(row.threadId(), Map.of("status", "no".equals(said) ? "declined" : "superseded"), run.now());
            return Map.of("go", RECORD, "outcome", "no".equals(said) ? "declined" : said, "reply",
                    "OK, nothing was sent.");
        }
        // Bound to the exact details: the card, its hash, and the hash of what would be sent now.
        String recomputed = ActionRules.argsHash(state.text("kind"), state.number("actor"), read(row.args()));
        if (!cardId.toString().equals(state.text("answer_card_id"))
                || !state.text("hash").equals(state.text("answer_hash")) || !recomputed.equals(state.text("hash"))
                || state.number("answer_by") != state.number("actor")) {
            throw new IllegalStateException("an answer reached the graph that the claim should have refused");
        }
        audit(row, run, "confirmed", "confirmed:" + cardId,
                Fields.none().answer(said).cardId(cardId).hash(state.text("hash")));
        return go(SEND);
    }

    /** Exactly once: claim the ledger, check again with the user's own token, then write. */
    private Map<String, Object> send(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        UUID cardId = row.cardId();
        if ("waiting".equals(row.status()) || "done".equals(row.status())) { // sent before this node was run again
            return Map.of("go", afterSend(state), "horilla_request_id",
                    row.horillaRequestId() == null ? 0 : row.horillaRequestId(), "outcome", "sent", "reply",
                    "That was already sent.");
        }
        boolean first = store.change(row.threadId(), List.of("confirmed"), Map.of("status", "sending"), run.now());
        if (!first && !"sending".equals(row.status())) {
            throw new StillSending(row.status());
        }
        audit(row, run, "sending", "sending:" + cardId, Fields.none().hash(state.text("hash")).cardId(cardId));
        try {
            if (horilla.whoami(run.user().token()) != state.number("actor")) {
                return refuse(row, run, "That is not your card. Nothing was sent.", null);
            }
            return switch (state.text("kind")) {
                case "request" -> sendRequest(state, row, run);
                case "cancel" -> sendCancel(state, row, run);
                default -> sendDecision(state, row, run, !first);
            };
        } catch (HorillaException.Unavailable e) {
            audit(row, run, "send_unknown", null, Fields.none().detail("horilla_unavailable").cardId(cardId));
            throw new SendUnknown();
        }
    }

    /** The second pause is over: the manager decided, or the employee withdrew the request. */
    private Map<String, Object> waitForManager(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        String status = state.text("status");
        audit(row, run, status, "decided:" + status, Fields.none().request(requestId(state)));
        store.change(row.threadId(), Map.of("status", "done"), run.now());
        return Map.of("decision", status);
    }

    private Map<String, Object> record(ActionState state, RunnableConfig config) {
        Run run = run(config);
        ActionRow row = row(state);
        String detail = !state.text("decision").isEmpty() ? state.text("decision") : state.text("outcome");
        audit(row, run, "recorded", "recorded", Fields.none().request(requestId(state)).detail(detail.isEmpty() ? null : detail));
        return Map.of();
    }

    private static Integer requestId(ActionState state) {
        return state.number("horilla_request_id") == 0 ? null : state.number("horilla_request_id");
    }

    // ---- check: our code decides ----------------------------------------------------------------

    private record Checked(Map<String, Object> args, List<List<String>> lines, String problem) {
        static Checked refused(String problem) {
            return new Checked(Map.of(), List.of(), problem);
        }
    }

    private Checked checkRequest(Run run, Map<String, Object> proposal) {
        LocalDate start = LocalDate.parse((String) proposal.get("start_date"));
        LocalDate end = LocalDate.parse((String) proposal.get("end_date"));
        Integer wantedId = proposal.get("leave_type_id") instanceof Number n ? n.intValue() : null; // a card shown again
        Object named = proposal.get("leave_type");
        String wanted = wantedId != null ? null
                : named == null || String.valueOf(named).isBlank() ? "Annual Leave" : String.valueOf(named).strip();
        String problem = ActionRules.dateProblem(start, end, today(run));
        if (problem != null) {
            return Checked.refused(switch (problem) {
                case "not_future" -> "Leave can only be asked for future dates. " + ASK_DATES;
                case "end_before_start" -> "The last day is before the first. " + ASK_DATES;
                case "too_far" -> "That is more than a year ahead. " + ASK_DATES;
                case "no_working_days" -> "Those dates are all at the weekend. " + ASK_DATES;
                default -> "That is more than " + ActionRules.MAX_WORKING_DAYS + " working days. "
                        + "Please ask HR for a long absence.";
            });
        }
        String token = run.user().token();
        List<Balance> balances = horilla.balances(token);
        Balance match = balances.stream().filter(b -> (wantedId != null && b.leaveTypeId() == wantedId)
                || (wanted != null && b.leaveType().equalsIgnoreCase(wanted))).findFirst().orElse(null);
        if (match == null) {
            String known = String.join(", ", balances.stream().map(Balance::leaveType).toList());
            return Checked.refused("You don't have " + (wanted != null ? wanted : "that leave type")
                    + ". Which type do you mean: " + known + "?");
        }
        int days = ActionRules.workingDays(start, end);
        if (days > match.days()) {
            return Checked.refused("That is " + days + " working days, but you have "
                    + ActionRules.daysText(match.days()) + " days of " + match.leaveType() + " left. " + ASK_DATES);
        }
        if (!overlaps(horilla.myRequests(token), start, end).isEmpty()) {
            return Checked.refused("You already have a leave request on those dates. Which other dates?");
        }
        String reason = proposal.get("reason") == null ? "" : String.valueOf(proposal.get("reason"));
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("leave_type_id", match.leaveTypeId());
        args.put("leave_type", match.leaveType());
        args.put("start_date", start.toString());
        args.put("end_date", end.toString());
        args.put("days", days);
        args.put("reason", reason);
        List<List<String>> lines = new ArrayList<>(List.of(List.of("Who", run.user().name()),
                List.of("Leave type", match.leaveType()), List.of("Dates", ActionRules.datesText(start, end)),
                List.of("Working days", ActionRules.daysText(days)),
                List.of("Balance", ActionRules.daysText(match.days()) + " \u2192 "
                        + ActionRules.daysText(match.days() - days))));
        if (!reason.isEmpty()) {
            lines.add(List.of("Reason", reason));
        }
        return new Checked(args, lines, null);
    }

    private Checked checkCancel(Run run, Map<String, Object> proposal) {
        LocalDate on = LocalDate.parse((String) proposal.get("start_date"));
        String token = run.user().token();
        List<LeaveRequest> mine = horilla.myRequests(token);
        LeaveRequest found;
        if (proposal.get("request_id") instanceof Number id) {
            found = mine.stream().filter(r -> r.id() == id.intValue()).findFirst().orElse(null);
        } else {
            found = mine.stream().filter(r -> !r.start().isAfter(on) && !r.end().isBefore(on)
                    && !List.of("cancelled", "rejected").contains(r.status())).findFirst().orElse(null);
        }
        if (found == null) {
            return Checked.refused("I can't find a leave request of yours on " + ActionRules.dayText(on) + ".");
        }
        if (!"requested".equals(found.status())) {
            return Checked.refused("Only a request that is still waiting for approval can be cancelled here. "
                    + "Please use the Leave page in Horilla for this one.");
        }
        Double balance = horilla.balances(token).stream().filter(b -> b.leaveTypeId() == found.leaveTypeId())
                .map(Balance::days).findFirst().orElse(null);
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("request_id", found.id());
        args.put("start_date", found.start().toString());
        args.put("end_date", found.end().toString());
        args.put("leave_type_id", found.leaveTypeId());
        List<List<String>> lines = List.of(List.of("Who", run.user().name()), List.of("Leave type", found.leaveType()),
                List.of("Dates", ActionRules.datesText(found.start(), found.end())),
                List.of("Working days", ActionRules.daysText(found.days())), List.of("Status", "waiting for approval"),
                List.of("Balance", balance == null ? "-" : ActionRules.daysText(balance) + " (unchanged)"));
        return new Checked(args, lines, null);
    }

    private Checked checkDecide(Run run, int actor) {
        LeaveRequest target = run.target();
        if (target == null || !"requested".equals(target.status())) {
            return Checked.refused("That request is no longer waiting for a decision.");
        }
        if (target.employeeId() == null || target.employeeId() == actor) {
            // Never one's own request, whatever Horilla would allow.
            return Checked.refused("Nobody may approve or reject their own leave request.");
        }
        List<List<String>> lines = List.of(List.of("Employee", target.employee() == null ? "-" : target.employee()),
                List.of("Leave type", target.leaveType()),
                List.of("Dates", ActionRules.datesText(target.start(), target.end())),
                List.of("Working days", ActionRules.daysText(target.days())));
        return new Checked(target.details(), lines, null);
    }

    private static List<LeaveRequest> overlaps(List<LeaveRequest> requests, LocalDate start, LocalDate end) {
        return requests.stream().filter(r -> !List.of("cancelled", "rejected").contains(r.status())
                && !r.start().isAfter(end) && !r.end().isBefore(start)).toList();
    }

    // ---- send -----------------------------------------------------------------------------------

    private Map<String, Object> sendRequest(ActionState state, ActionRow row, Run run) {
        Map<String, Object> args = read(row.args());
        String token = run.user().token();
        LocalDate start = LocalDate.parse((String) args.get("start_date"));
        LocalDate end = LocalDate.parse((String) args.get("end_date"));
        String key = row.requestKey().toString();
        for (LeaveRequest r : overlaps(horilla.myRequests(token), start, end)) {
            if (horilla.myRequestNote(token, r.id()).contains(key)) {
                // Our own request from an earlier try whose answer was lost: never a second one.
                audit(row, run, "found_after_retry", "found_after_retry", Fields.none().request(r.id()));
                return sent(state, row, run, 200, r.id(), r.days(), null);
            }
            return refuse(row, run, "You already have a leave request on those dates.", null);
        }
        int typeId = ((Number) args.get("leave_type_id")).intValue();
        double left = horilla.balances(token).stream().filter(b -> b.leaveTypeId() == typeId).map(Balance::days)
                .findFirst().orElse(0.0);
        if (left < ((Number) args.get("days")).intValue()) {
            return refuse(row, run, "Your balance is no longer enough. Nothing was sent.", null);
        }
        Result result = horilla.create(token, args, key);
        if (result.status() != 201 || result.body() == null || !result.body().has("id")) {
            return refuse(row, run, horillaRefusal(result.body()), result.status());
        }
        return sent(state, row, run, result.status(), result.body().path("id").asInt(),
                result.body().path("requested_days").asDouble(), null);
    }

    private Map<String, Object> sendCancel(ActionState state, ActionRow row, Run run) {
        int requestId = ((Number) read(row.args()).get("request_id")).intValue();
        LeaveRequest mine = horilla.myRequests(run.user().token()).stream().filter(r -> r.id() == requestId)
                .findFirst().orElse(null);
        if (mine == null) { // already withdrawn, by an earlier try or in Horilla
            return sent(state, row, run, 200, requestId, null, null);
        }
        if (!"requested".equals(mine.status())) {
            return refuse(row, run, "That request is no longer waiting, so it was not cancelled here.", null);
        }
        Result result = horilla.withdraw(run.user().token(), requestId);
        if (result.status() != 200) {
            return refuse(row, run, horillaRefusal(result.body()), result.status());
        }
        return sent(state, row, run, 200, requestId, null, null);
    }

    private Map<String, Object> sendDecision(ActionState state, ActionRow row, Run run, boolean retry) {
        Map<String, Object> args = read(row.args());
        int requestId = ((Number) args.get("request_id")).intValue();
        int actor = state.number("actor");
        if (((Number) args.get("employee_id")).intValue() == actor) {
            return refuse(row, run, "Nobody may approve or reject their own leave request.", null);
        }
        boolean approve = "approve".equals(state.text("answer"));
        String token = run.user().token();
        LeaveRequest now = horilla.teamWaiting(token).stream().filter(r -> r.id() == requestId).findFirst()
                .orElse(null);
        if (now == null && retry) {
            // An earlier try whose answer was lost may have decided it already: never decide twice.
            String decided = approve ? "approved" : "rejected";
            if (decided.equals(horilla.teamRequestStatus(token, requestId))) {
                audit(row, run, "found_after_retry", "found_after_retry", Fields.none().request(requestId));
                return sent(state, row, run, 200, requestId, null, decided);
            }
        }
        // Compared by hash, never by Map.equals: the same details are the same hash.
        if (now == null || !ActionRules.argsHash("decide", actor, now.details())
                .equals(ActionRules.argsHash("decide", actor, args))) {
            return refuse(row, run, "That request changed or is no longer waiting. Nothing was sent.", null);
        }
        Result result = horilla.decide(token, requestId, approve);
        if (result.status() != 200) {
            return refuse(row, run, horillaRefusal(result.body()), result.status());
        }
        return sent(state, row, run, 200, requestId, null, approve ? "approved" : "rejected");
    }

    private Map<String, Object> sent(ActionState state, ActionRow row, Run run, int status, int requestId, Double days,
                                     String decision) {
        UUID cardId = row.cardId();
        String kind = state.text("kind");
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("status", "request".equals(kind) ? "waiting" : "done");
        changes.put("horilla_request_id", requestId);
        store.change(row.threadId(), changes, run.now());
        audit(row, run, "sent", "sent:" + cardId, Fields.none().horillaStatus(status).request(requestId).cardId(cardId)
                .hash(state.text("hash")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("horilla_request_id", requestId);
        out.put("outcome", "sent");
        if ("request".equals(kind)) {
            Map<String, Object> args = read(row.args());
            int cardDays = ((Number) args.get("days")).intValue();
            String note = "";
            if (days != null && days != cardDays) {
                // The card said one number, Horilla counted another (a public holiday): say so.
                audit(row, run, "days_differ", "days_differ",
                        Fields.none().detail("card=" + cardDays + " horilla=" + ActionRules.daysText(days)));
                note = " Horilla counted " + ActionRules.daysText(days) + " working days, not " + cardDays
                        + ", probably because of a public holiday.";
            }
            audit(row, run, "waiting", "waiting", Fields.none().request(requestId));
            out.put("reply", "Sent. Your request for " + cardDays + " days of " + args.get("leave_type")
                    + " is in Horilla, waiting for your manager." + note);
            out.put("go", WAIT);
            return out;
        }
        if ("cancel".equals(kind)) {
            out.put("reply", "Done. That leave request is cancelled, and your balance is unchanged.");
        } else {
            out.put("reply", ("approved".equals(decision) ? "Approved. " : "Rejected. ") + employeeOf(row)
                    + "'s request is " + decision + " in Horilla.");
        }
        out.put("decision", decision != null ? decision : "withdrawn");
        out.put("go", RECORD);
        return out;
    }

    /** The first line of a manager's card is the employee. */
    private String employeeOf(ActionRow row) {
        return json.readTree(row.card()).path("lines").path(0).path(1).asString("");
    }

    private static String afterSend(ActionState state) {
        return "request".equals(state.text("kind")) ? WAIT : RECORD;
    }

    private Map<String, Object> refuse(ActionRow row, Run run, String reply, Integer status) {
        audit(row, run, status != null ? "horilla_refused" : "refused_at_send", "refused_at_send",
                Fields.none().horillaStatus(status));
        store.change(row.threadId(), Map.of("status", "failed"), run.now());
        return Map.of("go", RECORD, "outcome", "refused", "reply", reply);
    }

    private static String horillaRefusal(JsonNode body) {
        String said = body == null ? "" : body.toString().toLowerCase(Locale.ROOT);
        for (var entry : HORILLA_SAYS.entrySet()) {
            if (said.contains(entry.getKey())) {
                return entry.getValue() + " Nothing was changed.";
            }
        }
        return "Horilla did not accept this, so nothing was changed.";
    }

    // ---- small helpers --------------------------------------------------------------------------

    private static Map<String, Object> go(String next) {
        return Map.of("go", next);
    }

    private static Map<String, Object> end(String outcome, String reply) {
        return Map.of("go", END, "outcome", outcome, "reply", reply);
    }

    private static Run run(RunnableConfig config) {
        return (Run) config.metadata(RUN).orElseThrow(() -> new IllegalStateException("a run without its context"));
    }

    private static LocalDate today(Run run) {
        return run.now().atZone(ZoneOffset.UTC).toLocalDate();
    }

    private ActionRow row(ActionState state) {
        return store.get(UUID.fromString(state.text("thread_id")))
                .orElseThrow(() -> new IllegalStateException("the action is not known"));
    }

    private void audit(ActionRow row, Run run, String step, String key, Fields fields) {
        store.audit(row, step, key, null, fields, run.now());
    }

    private String write(Object value) {
        return json.writeValueAsString(value);
    }

    private Map<String, Object> read(String text) {
        return json.readValue(text, MAP);
    }
}
