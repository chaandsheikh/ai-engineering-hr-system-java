package org.studyeasy.hrassistant.assistant;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.studyeasy.hrassistant.horilla.HorillaData.Balance;
import org.studyeasy.hrassistant.horilla.HorillaData.LeaveItem;
import org.studyeasy.hrassistant.horilla.HorillaData.Person;

/** Plain-text answers built only from data Horilla returned for this user. */
public final class Replies {

    private Replies() {}

    public static final String HELP = "I can tell you your leave balance, your leave requests, your job details, "
            + "and, if Horilla lets you see them, your team and their leave.";
    public static final String REFUSED =
            "Pay, salary and payroll questions aren't available in the assistant yet. Please ask HR.";
    public static final String NOT_ALLOWED = "Your Horilla permissions don't let you see that.";
    public static final String OWN_ONLY = "I can only show your own leave and attendance, not anyone else's. "
            + "Managers can see their team's requests on the Leave page in Horilla.";
    public static final String READ_ONLY =
            "I can't submit, approve or change anything. Please use the Leave page in Horilla for that.";
    public static final String ASK_IN_FULL = "I can't tell what that refers to. Please ask the full question, "
            + "for example: who approves annual leave?";
    public static final String NO_SPEECH = "Sorry, I didn't catch that. Please try again, or type your question.";

    public static final String POLICY_NOT_FOUND =
            "I can't find that in the policies that apply to you. Please contact People Operations.";
    public static final String POLICY_UNAVAILABLE = "I can't search the company policies right now. "
            + "Please try again in a minute, or contact People Operations.";

    public static String officeNotCovered(String office) {
        return "The published policies don't cover your office (" + office + "). Please contact People Operations.";
    }

    /** The rule itself, word for word. */
    public static String policyQuote(String document, String version, String section, String text) {
        String where = section != null ? "section " + section + " of " + document : document;
        return "From " + where + " (version " + version + "):\n" + text;
    }

    public static String greeting(String firstName) {
        return firstName.isEmpty() ? "Hello! " + HELP : "Hello " + firstName + "! " + HELP;
    }

    public static String balances(List<Balance> rows) {
        if (rows.isEmpty()) {
            return "Horilla shows no leave balance for you.";
        }
        List<String> parts = new ArrayList<>();
        for (Balance b : rows) {
            parts.add(g(b.availableDays()) + " days of " + b.leaveType());
        }
        return "You have " + join(parts) + " left.";
    }

    public static String myRequests(List<LeaveItem> rows) {
        if (rows.isEmpty()) {
            return "You have no leave requests in Horilla.";
        }
        return "Your leave requests:\n" + rows.stream()
                .map(r -> r.leaveType() + ": " + r.startDate() + " to " + r.endDate() + ", " + g(r.days())
                        + " days, " + r.status())
                .collect(Collectors.joining("\n"));
    }

    public static String teamRequests(List<LeaveItem> rows) {
        if (rows.isEmpty()) {
            return "There are no leave requests you can see.";
        }
        return "Leave requests you can see:\n" + rows.stream()
                .map(r -> r.employee() + ": " + r.leaveType() + ", " + r.startDate() + " to " + r.endDate() + ", "
                        + g(r.days()) + " days, " + r.status())
                .collect(Collectors.joining("\n"));
    }

    public static String profile(Person p) {
        StringBuilder text = new StringBuilder("You are " + (p.job() == null ? "in an unnamed role" : p.job()));
        if (p.department() != null) {
            text.append(" in ").append(p.department());
        }
        text.append('.');
        if (p.manager() != null) {
            text.append(" You report to ").append(p.manager()).append('.');
        }
        if (p.location() != null) {
            text.append(" Location: ").append(p.location()).append('.');
        }
        if (p.joined() != null) {
            text.append(" Joined: ").append(p.joined()).append('.');
        }
        return text.toString();
    }

    public static String team(List<Person> people, int me) {
        List<Person> others = people.stream().filter(p -> p.employeeId() != me).toList();
        if (others.isEmpty()) {
            return "Horilla doesn't show you anyone else's work record, so I can't list a team.";
        }
        return "People you can see in Horilla:\n" + others.stream()
                .map(p -> p.name() + ": " + dash(p.job()) + ", " + dash(p.department()))
                .collect(Collectors.joining("\n"));
    }

    public static String colleague(Person p) {
        StringBuilder text = new StringBuilder(p.name() + " is " + (p.job() == null ? "in an unnamed role" : p.job()));
        if (p.department() != null) {
            text.append(" in ").append(p.department());
        }
        text.append('.');
        if (p.manager() != null) {
            text.append(" Reports to ").append(p.manager()).append('.');
        }
        return text.toString();
    }

    /** 12.0 becomes "12", 2.5 stays "2.5" (like Python's {:g}). */
    public static String g(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String dash(String s) {
        return s == null ? "-" : s;
    }

    private static String join(List<String> parts) {
        if (parts.size() == 1) {
            return parts.get(0);
        }
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }
}
