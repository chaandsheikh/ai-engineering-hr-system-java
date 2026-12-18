package org.studyeasy.hrassistant.support;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.studyeasy.hrassistant.auth.CurrentUser;
import org.studyeasy.hrassistant.policy.PolicySearcher;
import org.studyeasy.hrassistant.policy.Reader;

/** The policy search with a script: what it finds, or that it is down. Records who asked what. */
public class FakePolicies implements PolicySearcher {

    public static final Reader LONDON = new Reader(1, "Northwind Analytics", "London", "Full-time", false);

    public record Asked(int employeeId, String query) {}

    public volatile Found found = new Found(List.of(), LONDON);
    public volatile RuntimeException error;
    public final List<Asked> queries = new CopyOnWriteArrayList<>();

    public static Hit rule(String section, String body, double score, boolean suspicious) {
        return new Hit(11, java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), "NW-HR-POL-001",
                "Handbook", "3.0", section, "London", "4. Leave > 4.3 Carry-over > " + section + " London", body, 4,
                suspicious, List.of(), score);
    }

    public static Hit rule() {
        return rule("4.3.2", "Use them by 30 June.", 5.0, false);
    }

    public void finds(Hit... hits) {
        found = new Found(List.of(hits), LONDON);
    }

    public void reset() {
        found = new Found(List.of(), LONDON);
        error = null;
        queries.clear();
    }

    @Override
    public Found search(CurrentUser user, String query) {
        queries.add(new Asked(user.employeeId(), query));
        if (error != null) {
            throw error;
        }
        return found;
    }

    @TestConfiguration
    public static class Config {
        @Bean
        @Primary
        FakePolicies fakePolicies() {
            return new FakePolicies();
        }
    }
}
