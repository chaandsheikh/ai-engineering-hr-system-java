package org.studyeasy.hrassistant.actions;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.studyeasy.hrassistant.actions.ActionService.Reply;
import org.studyeasy.hrassistant.auth.AuthInterceptor;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.horilla.HorillaException;

/**
 * The panel's cards: list the open ones, and answer one. Who answers is the verified login; the body names only the
 * card, its hash and the answer.
 */
@RestController
public class ActionController {

    private static final Logger log = LoggerFactory.getLogger(ActionController.class);

    public record Answer(@NotNull UUID cardId, @NotNull @Pattern(regexp = "^[0-9a-f]{64}$") String hash,
                         @NotNull @Pattern(regexp = "yes|no|approve|reject") String answer) {}

    public record ActionResponse(String reply, String outcome, Map<String, Object> card) {}

    public record Cards(List<Map<String, Object>> cards) {}

    private final ActionService actions;

    public ActionController(ActionService actions) {
        this.actions = actions;
    }

    @GetMapping("/v1/actions/cards")
    public Cards cards(@RequestAttribute(AuthInterceptor.USER) CurrentUser user) {
        try {
            return new Cards(actions.cards(user));
        } catch (HorillaException.NotSignedIn e) {
            throw e;
        } catch (DataAccessException | TransactionException | IllegalStateException | HorillaException
                 | ActionService.Busy e) {
            // The panel works without cards; nothing is lost, they come back next time.
            log.warn("cards unavailable employee={} error={}", user.employeeId(), e.getClass().getSimpleName());
            return new Cards(List.of());
        }
    }

    @PostMapping("/v1/actions/{thread}")
    public ActionResponse answer(@RequestAttribute(AuthInterceptor.USER) CurrentUser user, @PathVariable UUID thread,
                                 @Valid @RequestBody Answer body) {
        try {
            Reply reply = actions.press(user, thread, body.cardId(), body.hash(), body.answer());
            return new ActionResponse(reply.reply(), reply.outcome(), reply.card());
        } catch (ActionService.Busy e) {
            return new ActionResponse("That card is being sent right now.", "busy", null);
        }
    }
}
