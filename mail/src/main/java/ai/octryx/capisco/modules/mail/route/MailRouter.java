package ai.octryx.capisco.modules.mail.route;

import ai.octryx.capisco.modules.mail.intake.Mailbox;
import ai.octryx.capisco.modules.mail.intake.Mailboxes;
import ai.octryx.capisco.modules.mail.parse.Classification;
import ai.octryx.capisco.modules.mail.parse.ParsedMail;
import ai.octryx.capisco.modules.mail.route.RouteDecision.Outcome;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;

import java.util.*;

/**
 * Routes mail that answers nothing known: the first applying rule by priority decides, rules in simulation are only
 * reported, and without a rule personal mail goes to the mailbox's default target. A target outside the tenant or
 * unknown sends the mail to review instead.
 */
public final class MailRouter {

    private final ConfigRecords rules;
    private final Mailboxes mailboxes;

    public MailRouter(ConfigRecords rules, Mailboxes mailboxes) {
        this.rules = rules;
        this.mailboxes = mailboxes;
    }

    /** All rules, lowest priority number first, then by id. */
    public List<RoutingRule> rules() {
        return rules.all().stream().map(RoutingRule::from)
                .sorted(Comparator.comparingInt(RoutingRule::priority).thenComparing(RoutingRule::id)).toList();
    }

    /** The mailbox scopes answers may be found in: the mailbox, its default target and its rules' targets. */
    public List<Long> scopes(Mailbox mailbox) {
        LinkedHashSet<Long> out = new LinkedHashSet<>();
        out.add(mailbox.accountId());
        out.add(mailbox.policy().fallbackTarget());
        for (RoutingRule rule : rules()) {
            boolean applies = rule.enabled() && !rule.simulate() && rule.action() == RoutingRule.Action.PLACE
                    && (rule.accounts().isEmpty() || rule.accounts().contains(mailbox.accountId()));
            if (applies) out.add(rule.target() == null ? mailbox.accountId() : rule.target());
        }
        return out.stream().filter(id -> mailboxes.refusal(mailbox, id).isEmpty()).toList();
    }

    public RouteDecision route(Mailbox mailbox, ParsedMail mail, Classification classification) {
        return route(mailbox, RouteInput.of(mailbox.accountId(), mail, classification.kind()), null);
    }

    /** Decides; {@code trace} (when given) receives one line per rule saying why it applied or not. */
    public RouteDecision route(Mailbox mailbox, RouteInput in, List<String> trace) {
        List<String> simulated = new ArrayList<>();
        for (RoutingRule rule : rules()) {
            if (!rule.enabled()) {
                if (trace != null) trace.add(rule.name() + ": off");
                continue;
            }
            List<String> failed = new ArrayList<>();
            Optional<String> why = rule.match(in, failed);
            if (trace != null) {
                trace.add(rule.name() + (rule.simulate() ? " (simulation)" : "") + ": "
                        + why.map(w -> "matches - " + w).orElse("no - " + String.join(", ", failed)));
            }
            if (why.isEmpty()) continue;
            if (rule.simulate()) {
                simulated.add("rule '" + rule.name() + "' would " + verb(rule) + " (" + why.get() + ")");
                continue;
            }
            return decide(mailbox, rule, why.get(), simulated);
        }
        if (in.kind().automatic()) {
            return new RouteDecision(Outcome.IGNORE, null, null, null, 0,
                    "automatic mail without a matching conversation", simulated);
        }
        if (!mailbox.policy().allowNew()) {
            return new RouteDecision(Outcome.REVIEW, null, null, null, 0, "this mailbox starts no new conversations",
                    simulated);
        }
        long target = mailbox.policy().fallbackTarget();
        Optional<String> refusal = mailboxes.refusal(mailbox, target);
        if (refusal.isPresent()) return new RouteDecision(Outcome.REVIEW, null, null, null, 0, refusal.get(), simulated);
        String reason = target == mailbox.accountId() ? "no rule applies" : "no rule applies; the default target";
        return new RouteDecision(Outcome.PLACE, target, null, null, 0, reason, simulated);
    }

    private RouteDecision decide(Mailbox mailbox, RoutingRule rule, String why, List<String> simulated) {
        return switch (rule.action()) {
            case IGNORE -> new RouteDecision(Outcome.IGNORE, null, rule.id(), rule.name(), rule.version(), why, simulated);
            case REVIEW -> new RouteDecision(Outcome.REVIEW, null, rule.id(), rule.name(), rule.version(), why, simulated);
            case PLACE -> {
                long target = rule.target() == null ? mailbox.accountId() : rule.target();
                Optional<String> refusal = mailboxes.refusal(mailbox, target);
                yield refusal.map(r -> new RouteDecision(Outcome.REVIEW, null, rule.id(), rule.name(), rule.version(),
                                r, simulated))
                        .orElseGet(() -> new RouteDecision(Outcome.PLACE, target, rule.id(), rule.name(), rule.version(),
                                why, simulated));
            }
        };
    }

    private static String verb(RoutingRule rule) {
        return switch (rule.action()) {
            case PLACE -> "place into mailbox " + (rule.target() == null ? "itself" : rule.target());
            case REVIEW -> "send to review";
            case IGNORE -> "ignore";
        };
    }
}
