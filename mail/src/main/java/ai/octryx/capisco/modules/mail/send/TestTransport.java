package ai.octryx.capisco.modules.mail.send;

import ai.octryx.capisco.moduleapi.messaging.ModuleRecords;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import jakarta.mail.internet.MimeMessage;

import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The local test transport: a message is kept in the module (visible under diagnostics) and never delivered. Useful
 * to try identities, signatures and workflows before a real server is configured.
 */
public final class TestTransport {

    private static final int MAX_KEPT = 512 * 1024;

    private final ModuleRecords records;
    private final Clock clock;

    public TestTransport(ModuleRecords records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    public void keep(MimeMessage message, List<String> recipients, int attempt) throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        message.writeTo(raw);
        byte[] bytes = raw.toByteArray();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", message.getMessageID());
        data.put("subject", message.getSubject());
        data.put("recipients", recipients);
        data.put("at", clock.instant().toString());
        data.put("size", bytes.length);
        if (bytes.length <= MAX_KEPT) data.put("raw", Base64.getEncoder().encodeToString(bytes));
        records.put(MailCollections.TEST_TRANSPORT, message.getMessageID() + "#" + attempt, null, "KEPT", data);
    }
}
