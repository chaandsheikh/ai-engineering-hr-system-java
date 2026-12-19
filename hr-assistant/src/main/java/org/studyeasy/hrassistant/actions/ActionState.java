package org.studyeasy.hrassistant.actions;

import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;

/**
 * What the checkpoints keep of one action: ids, a hash, a few words that name a step. Never the token, never the
 * text of the message, never the card: those live in the run's context (never saved) and in the ledger row.
 *
 * <pre>
 *   thread_id, kind (request, cancel, decide), actor (employee id), hash
 *   answer, answer_card_id, answer_hash, answer_by     the last resume: a yes or no, and which card it was for
 *   status                                             the manager's decision, when it comes
 *   horilla_request_id, decision, outcome, reply
 *   go                                                 where the last node sent the flow
 * </pre>
 */
public class ActionState extends AgentState {

    public ActionState(Map<String, Object> init) {
        super(init);
    }

    public String text(String key) {
        return value(key).map(String::valueOf).orElse("");
    }

    public int number(String key) {
        return value(key).map(v -> ((Number) v).intValue()).orElse(0);
    }
}
