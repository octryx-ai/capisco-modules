package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.moduleapi.messaging.UserInfo;
import ai.octryx.capisco.modules.mail.config.MailIdentity;
import ai.octryx.capisco.modules.mail.config.SignatureRule;
import ai.octryx.capisco.modules.mail.store.ConfigRecords;
import ai.octryx.capisco.modules.mail.store.Values;

import java.time.LocalDate;
import java.util.*;

/**
 * Picks the signature of an outgoing mail: the sender's personal signature unless the workspace locks personal
 * signatures, else the rule of a team the sender belongs to, else the workspace default. A chosen rule of the same
 * workspace overrides all; {@code none} sends no signature.
 */
public final class SignatureResolver {

    /** The chosen signature: where it came from, its filled text and placeholders without a value. */
    public record Resolved(String source, String text, List<String> missing, String template) {
    }

    private final MessagingHost host;
    private final ConfigRecords rules;
    private final ConfigRecords personal;

    public SignatureResolver(MessagingHost host, ConfigRecords rules, ConfigRecords personal) {
        this.host = host;
        this.rules = rules;
        this.personal = personal;
    }

    public Resolved resolve(MailIdentity identity, long workspaceId, String username, String choice,
                            String conversationReference) {
        Map<String, String> values = values(identity, username, conversationReference);
        if ("none".equalsIgnoreCase(choice)) return new Resolved("none", "", List.of(), "");
        List<SignatureRule> inWorkspace = rules.all().stream().map(SignatureRule::from)
                .filter(r -> Objects.equals(r.workspaceId(), workspaceId)).toList();
        if (choice != null && !choice.isBlank() && !"auto".equalsIgnoreCase(choice)) {
            SignatureRule chosen = inWorkspace.stream().filter(r -> r.id().equals(choice.strip())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The signature " + choice + " is not one of this workspace"));
            return rendered("rule " + chosen.name(), chosen.text(), values);
        }
        Optional<SignatureRule> workspaceDefault = inWorkspace.stream()
                .filter(r -> SignatureRule.WORKSPACE.equals(r.scope())).findFirst();
        boolean locked = workspaceDefault.map(SignatureRule::lockPersonal).orElse(false);
        if (!locked && username != null) {
            var own = personal.find(username).map(r -> Values.text(r.data(), "text")).filter(t -> !t.isBlank());
            if (own.isPresent()) return rendered("personal", own.get(), values);
        }
        Set<String> groups = host.user(username).map(u -> Set.copyOf(u.groups())).orElse(Set.of());
        Optional<SignatureRule> team = inWorkspace.stream().filter(r -> SignatureRule.TEAM.equals(r.scope()))
                .filter(r -> r.team() != null && groups.contains(r.team())).findFirst();
        if (team.isPresent()) return rendered("team " + team.get().team(), team.get().text(), values);
        return workspaceDefault.map(r -> rendered("workspace default", r.text(), values))
                .orElse(new Resolved("none", "", List.of(), ""));
    }

    /** Whether personal signatures are locked in a workspace. */
    public boolean lockedIn(long workspaceId) {
        return rules.all().stream().map(SignatureRule::from).anyMatch(r -> Objects.equals(r.workspaceId(), workspaceId)
                && SignatureRule.WORKSPACE.equals(r.scope()) && r.lockPersonal());
    }

    /** Placeholder values for a sender and identity; missing ones stay out. */
    public Map<String, String> values(MailIdentity identity, String username, String conversationReference) {
        Map<String, String> values = new LinkedHashMap<>();
        Optional<UserInfo> user = host.user(username);
        user.ifPresent(u -> {
            values.put("user.name", u.displayName());
            values.put("user.email", u.email());
            values.put("user.username", u.username());
        });
        if (identity != null) {
            values.put("identity.name", identity.fromName() == null ? identity.name() : identity.fromName());
            values.put("identity.from", identity.fromAddress());
        }
        if (conversationReference != null) values.put("conversation.reference", conversationReference);
        values.put("date", LocalDate.now().toString());
        return values;
    }

    private static Resolved rendered(String source, String template, Map<String, String> values) {
        Placeholders.Rendered r = Placeholders.render(template, values);
        return new Resolved(source, r.text(), r.missing(), template);
    }
}
