package ai.octryx.capisco.modules.mail;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.html.MailBodyRenderer;
import ai.octryx.capisco.modules.mail.html.MailLayouts;
import ai.octryx.capisco.modules.mail.imap.ImapConnector;
import ai.octryx.capisco.modules.mail.intake.*;
import ai.octryx.capisco.modules.mail.net.MailLogins;
import ai.octryx.capisco.modules.mail.oauth.OAuthFlow;
import ai.octryx.capisco.modules.mail.oauth.OAuthTokens;
import ai.octryx.capisco.modules.mail.oauth.TokenHttp;
import ai.octryx.capisco.modules.mail.parse.MimeReader;
import ai.octryx.capisco.modules.mail.quarantine.Quarantine;
import ai.octryx.capisco.modules.mail.route.MailRouter;
import ai.octryx.capisco.modules.mail.send.*;
import ai.octryx.capisco.modules.mail.store.*;
import ai.octryx.capisco.modules.mail.thread.ReplyTokens;
import ai.octryx.capisco.modules.mail.thread.ThreadResolver;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.Set;

/**
 * The mail module's services for one host, shared by its adapter, channel, workflow and admin providers. Built
 * once per host on first use; everything durable lives in the host's record store.
 */
public final class MailModule {

    private static final Map<MessagingHost, MailModule> MODULES = new WeakHashMap<>();

    private final MessagingHost host;
    private final MailSettings settings;
    private final Clock clock;
    private final ConfigRecords profiles;
    private final ConfigRecords layouts;
    private final MailBodyRenderer bodyRenderer;
    private final ConfigRecords identities;
    private final ConfigRecords signatureRules;
    private final ConfigRecords personalSignatures;
    private final ConfigRecords oauthConnections;
    private final Diagnostics diagnostics;
    private final ReviewQueue review;
    private final MessageIndex index;
    private final SendThrottle throttle;
    private final IntakeLog intake;
    private final OAuthTokens tokens;
    private final OAuthFlow oauth;
    private final MailLogins logins;
    private final ImapConnector imap;
    private final SmtpTransport smtp;
    private final TestTransport testTransport;
    private final ReplyTokens replyTokens;
    private final MailPlacement placement;
    private final IntakeProcessor processor;
    private final SignatureResolver signatures;
    private final MailComposer composer;
    private final ReviewDecisions decisions;
    private final Mailboxes mailboxes;
    private final ConfigRecords routingRules;
    private final MailRouter router;
    private final Quarantine quarantine;
    private final LoopGuard guard;
    private final QuarantineDecisions quarantineDecisions;

    public MailModule(MessagingHost host, MailSettings settings, Clock clock) {
        this.host = host;
        this.settings = settings;
        this.clock = clock;
        var records = host.records();
        profiles = new ConfigRecords(records, MailCollections.SMTP_PROFILES, "smtp");
        layouts = new ConfigRecords(records, MailCollections.LAYOUTS, "layout");
        bodyRenderer = new MailBodyRenderer(host, Set.copyOf(Values.lowerList(
                Map.of("hosts", host.setting("mail.html-image-hosts").orElse("")), "hosts")));
        identities = new ConfigRecords(records, MailCollections.IDENTITIES, "id");
        signatureRules = new ConfigRecords(records, MailCollections.SIGNATURES, "sig");
        personalSignatures = new ConfigRecords(records, MailCollections.PERSONAL_SIGNATURES, "own");
        oauthConnections = new ConfigRecords(records, MailCollections.OAUTH, "oauth");
        diagnostics = new Diagnostics(records, clock, settings.diagnosticsDays());
        review = new ReviewQueue(records, clock);
        index = new MessageIndex(records);
        guard = new LoopGuard(records, clock, settings.protection());
        throttle = new SendThrottle(records, clock, settings.automaticPerRecipientHour(),
                settings.protection().identityPerHour(), guard);
        mailboxes = new Mailboxes(host);
        routingRules = new ConfigRecords(records, MailCollections.ROUTING_RULES, "route");
        router = new MailRouter(routingRules, mailboxes);
        quarantine = new Quarantine(records, clock);
        intake = new IntakeLog(records, clock);
        TokenHttp http = new TokenHttp(host.network(), Duration.ofSeconds(settings.timeoutSeconds()));
        tokens = new OAuthTokens(host, oauthConnections, http, clock);
        oauth = new OAuthFlow(records, oauthConnections, tokens, http, settings.oauthRedirectUri(), clock);
        logins = new MailLogins(host, tokens);
        imap = new ImapConnector(logins, settings);
        smtp = new SmtpTransport(logins, settings);
        testTransport = new TestTransport(records, clock);
        replyTokens = new ReplyTokens(host);
        placement = new MailPlacement(host, index, mailboxes);
        processor = new IntakeProcessor(intake, new MimeReader(settings),
                new ThreadResolver(host.conversations(), replyTokens), placement,
                new DeliveryReports(host.conversations(), index, diagnostics, clock), index, review, diagnostics,
                throttle, host.conversations(), router, quarantine, guard, settings.protection());
        signatures = new SignatureResolver(host, signatureRules, personalSignatures);
        composer = new MailComposer(host, identities, signatures, replyTokens, index, throttle, settings, clock, new MailLayouts(layouts), bodyRenderer);
        decisions = new ReviewDecisions(review, intake, placement, mailboxes, router, settings);
        quarantineDecisions = new QuarantineDecisions(quarantine, intake, processor, mailboxes);
    }

    /** The module of a host, created on first use with the host's settings. */
    public static MailModule of(MessagingHost host) {
        synchronized (MODULES) {
            return MODULES.computeIfAbsent(host, h -> new MailModule(h, MailSettings.from(h), Clock.systemUTC()));
        }
    }

    public MessagingHost host() { return host; }
    public MailSettings settings() { return settings; }
    public Clock clock() { return clock; }
    public ConfigRecords layouts() { return layouts; }
    public MailBodyRenderer bodyRenderer() { return bodyRenderer; }
    public ConfigRecords profiles() { return profiles; }
    public ConfigRecords identities() { return identities; }
    public ConfigRecords signatureRules() { return signatureRules; }
    public ConfigRecords personalSignatures() { return personalSignatures; }
    public ConfigRecords oauthConnections() { return oauthConnections; }
    public Diagnostics diagnostics() { return diagnostics; }
    public ReviewQueue review() { return review; }
    public MessageIndex index() { return index; }
    public IntakeLog intake() { return intake; }
    public OAuthTokens tokens() { return tokens; }
    public OAuthFlow oauth() { return oauth; }
    public ImapConnector imap() { return imap; }
    public SmtpTransport smtp() { return smtp; }
    public TestTransport testTransport() { return testTransport; }
    public MailPlacement placement() { return placement; }
    public IntakeProcessor processor() { return processor; }
    public SignatureResolver signatures() { return signatures; }
    public MailComposer composer() { return composer; }
    public ReviewDecisions decisions() { return decisions; }
    public Mailboxes mailboxes() { return mailboxes; }
    public ConfigRecords routingRules() { return routingRules; }
    public MailRouter router() { return router; }
    public Quarantine quarantine() { return quarantine; }
    public LoopGuard guard() { return guard; }
    public QuarantineDecisions quarantineDecisions() { return quarantineDecisions; }
}
