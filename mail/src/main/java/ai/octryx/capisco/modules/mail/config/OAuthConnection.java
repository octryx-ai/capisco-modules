package ai.octryx.capisco.modules.mail.config;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.Values;

/**
 * An OAuth 2.0 authorisation for one mailbox (Microsoft 365, Google or a custom server), used for XOAUTH2 by
 * accounts and SMTP profiles. The client secret is a variable reference; tokens are kept sealed in state fields.
 */
public record OAuthConnection(String id, String name, String provider, String clientId,
                              String clientSecretReference, String tenant, String mailbox, String authorizeUrl,
                              String tokenUrl, String revokeUrl, String scopes) {

    public static OAuthConnection from(StoredRecord record) {
        var v = record.data();
        return new OAuthConnection(record.key(), Values.text(v, "name", record.key()), Values.text(v, "provider", "custom"),
                Values.text(v, "clientId"), Values.text(v, "clientSecret"), Values.text(v, "tenant", "organizations"),
                Values.text(v, "mailbox"), Values.text(v, "authorizeUrl"), Values.text(v, "tokenUrl"),
                Values.text(v, "revokeUrl"), Values.text(v, "scopes"));
    }
}
