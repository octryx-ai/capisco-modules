package ai.octryx.capisco.modules.mail.html;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords.StoredRecord;
import ai.octryx.capisco.modules.mail.store.Values;

public record MailLayout(String id, String name, long workspace, String identity, String template,
                         String logoUrl, String logoAttachment, String accent, String footer) {

    public static final String DEFAULT_TEMPLATE = """
            <table role="presentation" width="100%" cellpadding="0" cellspacing="0"
                   style="background-color:#edf1f5;color:#142235;color-scheme:light;width:100%">
              <tr><td align="center" style="padding:16px">
                <table role="presentation" width="100%" cellpadding="0" cellspacing="0"
                       style="width:100%;max-width:600px;background-color:#ffffff;color:#142235;font-family:Arial,sans-serif">
                  <tr><td style="padding:24px 24px 16px;border-top:4px solid {{brand.accent}}">
                    {{brand.logo}}<div style="font-size:18px;font-weight:bold">{{identity.name}}</div>
                  </td></tr>
                  <tr><td style="padding:8px 24px 24px;font-size:16px;line-height:1.55;overflow-wrap:break-word">
                    <div>{{message}}</div><div style="margin-top:16px">{{signature}}</div>
                  </td></tr>
                  <tr><td style="padding:16px 24px;background-color:#f1f4f7;color:#394a5e;font-size:13px;line-height:1.5">
                    <div>{{conversation.reference}}</div><div style="white-space:pre-line">{{brand.footer}}</div>
                  </td></tr>
                </table>
              </td></tr>
            </table>
            """;

    static final String SIMPLE_TEMPLATE = "<div>{{message}}</div><div>{{signature}}</div>";

    public static MailLayout from(StoredRecord record) {
        var data = record.data();
        return new MailLayout(record.key(), Values.text(data, "name", record.key()),
                Values.longNumber(data, "workspaceId", -1), Values.text(data, "identity"),
                Values.text(data, "template", DEFAULT_TEMPLATE), Values.text(data, "logoUrl"),
                Values.text(data, "logoAttachment"), Values.text(data, "accent", "#28646d"),
                Values.text(data, "footer", ""));
    }

    public static MailLayout builtin(long workspace, boolean withLayout) {
        return new MailLayout(withLayout ? "default" : "none", "Default", workspace, null,
                withLayout ? DEFAULT_TEMPLATE : SIMPLE_TEMPLATE, null, null, "#28646d", "");
    }

    public boolean appliesTo(String identityId) {
        return identity == null || identity.equals(identityId);
    }
}
