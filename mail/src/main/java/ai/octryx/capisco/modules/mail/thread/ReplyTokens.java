package ai.octryx.capisco.modules.mail.thread;

import ai.octryx.capisco.moduleapi.messaging.MessagingHost;
import ai.octryx.capisco.modules.mail.store.MailCollections;
import ai.octryx.capisco.modules.mail.store.Values;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Message ids of sent mail carry a signed reply token: {@code <reference.nonce.mac@domain>}. An answer that quotes
 * such an id leads back to the conversation even without other matches; the token alone never grants access.
 */
public final class ReplyTokens {

    private static final Pattern ID = Pattern.compile("^<([A-Za-z][A-Za-z0-9]{0,9}-[A-Za-z0-9]{2,30})\\.([a-z2-7]{10})"
            + "\\.([a-z2-7]{16})@[^<>\\s]{1,200}>$");
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MessagingHost host;
    private volatile byte[] key;

    public ReplyTokens(MessagingHost host) {
        this.host = host;
    }

    /** A new message id for a message in the conversation. */
    public String messageId(String reference, String domain) {
        String nonce = random(10);
        return "<" + reference + "." + nonce + "." + mac(reference + "." + nonce) + "@" + domain + ">";
    }

    /** The conversation reference of one of our message ids with a valid token. */
    public Optional<String> reference(String messageId) {
        if (messageId == null) return Optional.empty();
        Matcher m = ID.matcher(messageId.strip());
        if (!m.matches()) return Optional.empty();
        String expected = mac(m.group(1) + "." + m.group(2));
        boolean valid = java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                m.group(3).getBytes(StandardCharsets.US_ASCII));
        return valid ? Optional.of(m.group(1)) : Optional.empty();
    }

    private String mac(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key(), "HmacSHA256"));
            byte[] digest = mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < 16; i++) out.append(ALPHABET.charAt((digest[i] & 0xff) % 32));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Reply tokens cannot be signed", e);
        }
    }

    /** The signing key, made once per installation and kept sealed. */
    private byte[] key() {
        byte[] current = key;
        if (current != null) return current;
        synchronized (this) {
            if (key != null) return key;
            var records = host.records();
            var stored = records.find(MailCollections.KEYS, "reply-token");
            if (stored.isEmpty()) {
                byte[] fresh = new byte[32];
                RANDOM.nextBytes(fresh);
                String sealed = host.secrets().seal(Base64.getEncoder().encodeToString(fresh));
                records.insert(MailCollections.KEYS, "reply-token", null, "KEY", Map.of("sealed", sealed));
                stored = records.find(MailCollections.KEYS, "reply-token");
            }
            String sealed = Values.text(stored.orElseThrow().data(), "sealed");
            key = Base64.getDecoder().decode(host.secrets().open(sealed)
                    .orElseThrow(() -> new IllegalStateException("The reply token key cannot be opened")));
            return key;
        }
    }

    private static String random(int length) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < length; i++) out.append(ALPHABET.charAt(RANDOM.nextInt(32)));
        return out.toString();
    }
}
