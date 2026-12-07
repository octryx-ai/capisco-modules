package ai.octryx.capisco.modules.mail.store;

/** Names of the record collections the mail module keeps in the host's module record store. */
public final class MailCollections {

    public static final String SMTP_PROFILES = "mail.smtp-profile";
    public static final String LAYOUTS = "mail.layout";
    public static final String IDENTITIES = "mail.identity";
    public static final String SIGNATURES = "mail.signature";
    public static final String PERSONAL_SIGNATURES = "mail.personal-signature";
    public static final String OAUTH = "mail.oauth";
    public static final String OAUTH_STATES = "mail.oauth-state";
    public static final String MESSAGES = "mail.message";
    public static final String SENT = "mail.sent";
    public static final String DIAGNOSTICS = "mail.diagnostic";
    public static final String REVIEW = "mail.review";
    public static final String THROTTLE = "mail.throttle";
    public static final String AUTOMATIC_SENDERS = "mail.automatic-sender";
    public static final String TEST_TRANSPORT = "mail.test-transport";
    public static final String KEYS = "mail.key";
    public static final String MAILBOXES = "mail.mailbox";
    public static final String QUARANTINE = "mail.quarantine";
    public static final String ROUTING_RULES = "mail.routing-rule";
    public static final String LOOP = "mail.loop";

    private MailCollections() {
    }

    /** One intake collection per inbound account, so a poll lists only its own pending deliveries. */
    public static String intake(long accountId) {
        return "mail.intake.a" + accountId;
    }
}
