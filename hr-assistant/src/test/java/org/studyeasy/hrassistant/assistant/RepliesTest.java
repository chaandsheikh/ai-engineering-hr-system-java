package org.studyeasy.hrassistant.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.studyeasy.hrassistant.horilla.HorillaData.Balance;

class RepliesTest {

    @Test
    void wholeNumbersHaveNoDecimalPoint() {
        assertThat(Replies.g(12.0)).isEqualTo("12");
        assertThat(Replies.g(2.5)).isEqualTo("2.5");
        assertThat(Replies.g(0.0)).isEqualTo("0");
    }

    @Test
    void balancesAreJoinedInPlainWords() {
        assertThat(Replies.balances(List.of(new Balance("Annual Leave", 12)))).isEqualTo("You have 12 days of Annual Leave left.");
        assertThat(Replies.balances(List.of(new Balance("Annual Leave", 12), new Balance("Sick Leave", 10), new Balance("Casual", 1.5))))
                .isEqualTo("You have 12 days of Annual Leave, 10 days of Sick Leave and 1.5 days of Casual left.");
        assertThat(Replies.balances(List.of())).isEqualTo("Horilla shows no leave balance for you.");
    }

    @Test
    void greetingUsesTheFirstName() {
        assertThat(Replies.greeting("Maya")).startsWith("Hello Maya!");
        assertThat(Replies.greeting("")).startsWith("Hello! ");
    }
}
