package ai.octryx.capisco.modules.mail.imap;

import ai.octryx.capisco.moduleapi.inbound.AdapterAccount;
import ai.octryx.capisco.moduleapi.inbound.InboundSession;
import ai.octryx.capisco.moduleapi.inbound.PollOutcome;
import ai.octryx.capisco.modules.mail.MailModule;
import ai.octryx.capisco.modules.mail.intake.IntakeLog;
import ai.octryx.capisco.modules.mail.quarantine.Quarantine;
import ai.octryx.capisco.modules.mail.store.Diagnostics;
import ai.octryx.capisco.modules.mail.store.Values;
import jakarta.mail.*;

import java.io.ByteArrayOutputStream;
import java.util.*;

/**
 * One open mailbox: a poll finishes earlier deliveries, then fetches above the UID cursor and stores each delivery
 * durably before the cursor moves. A changed UIDVALIDITY restarts the folder; content hashes keep placed mail single.
 */
final class ImapSession implements InboundSession {

    private static final long RELEASE_FACTOR = 4;

    private final MailModule module;
    private final AdapterAccount account;
    private final ImapAccount imap;
    private Store store;

    ImapSession(MailModule module, AdapterAccount account, ImapAccount imap, Store store) {
        this.module = module;
        this.account = account;
        this.imap = imap;
        this.store = store;
    }

    @Override
    public PollOutcome poll() throws Exception {
        int batch = module.settings().batchSize();
        module.mailboxes().remember(imap.mailbox());
        module.processor().processPending(imap.mailbox(), batch);
        if (!store.isConnected()) store = module.imap().connect(imap.server());
        Folder folder = store.getFolder(imap.folder());
        if (!folder.exists()) throw new MessagingException("The folder " + imap.folder() + " does not exist");
        boolean changes = !"keep".equals(imap.afterIntake());
        folder.open(changes ? Folder.READ_WRITE : Folder.READ_ONLY);
        try {
            UIDFolder uids = (UIDFolder) folder;
            long validity = uids.getUIDValidity();
            long last = cursor(validity);
            refetch(uids, validity);
            Message[] found = uids.getMessagesByUID(last + 1, UIDFolder.MAXUID);
            FetchProfile profile = new FetchProfile();
            profile.add(UIDFolder.FetchProfileItem.UID);
            profile.add(FetchProfile.Item.SIZE);
            folder.fetch(found, profile);
            List<Message> fresh = new ArrayList<>();
            for (Message m : found) if (uids.getUID(m) > last) fresh.add(m);
            fresh.sort(Comparator.comparingLong(m -> uid(uids, m)));
            boolean more = fresh.size() > batch;
            List<Message> now = fresh.subList(0, Math.min(batch, fresh.size()));
            Map<Long, Message> fetched = new LinkedHashMap<>();
            int received = 0;
            for (Message message : now) {
                long uid = uid(uids, message);
                if (store(message, validity, uid)) received++;
                account.saveCursor("lastUid", String.valueOf(uid));
                fetched.put(uid, message);
            }
            module.processor().processPending(imap.mailbox(), batch);
            if (changes) afterIntake(folder, validity, fetched);
            if (received > 0 || more) {
                module.diagnostics().record(Diagnostics.Kind.POLL, account.id(), null, imap.folder(), "ok",
                        received + " new" + (more ? ", more waiting" : ""));
            }
            return new PollOutcome(received, more, null);
        } finally {
            if (folder.isOpen()) folder.close(changes && "move".equals(imap.afterIntake()));
        }
    }

    /** The UID position for this UIDVALIDITY; a changed UIDVALIDITY starts again at zero. */
    private long cursor(long validity) {
        String known = account.cursor("uidValidity").orElse(null);
        if (known != null && known.equals(String.valueOf(validity))) {
            return Long.parseLong(account.cursor("lastUid").orElse("0"));
        }
        if (known != null) {
            module.diagnostics().record(Diagnostics.Kind.POLL, account.id(), null, imap.folder(), "UIDVALIDITY changed",
                    "from " + known + " to " + validity + "; reading the folder again, known mail is recognised by content");
        }
        account.saveCursor("uidValidity", String.valueOf(validity));
        account.saveCursor("lastUid", "0");
        return 0;
    }

    private boolean store(Message message, long validity, long uid) throws Exception {
        IntakeLog intake = module.intake();
        long max = module.settings().maxMessageBytes();
        long size = message.getSize();
        if (size > max) return refuse(validity, uid, size);
        ByteArrayOutputStream raw = new ByteArrayOutputStream(Math.max(1024, (int) Math.min(size, 1 << 20)));
        message.writeTo(raw);
        if (raw.size() > max) return refuse(validity, uid, raw.size());
        return intake.receive(imap.mailbox(), imap.folder(), validity, uid, raw.toByteArray());
    }

    /** Leaves a too large mail on the server and holds a note of it, so a person can still have it read as text. */
    private boolean refuse(long validity, long uid, long size) {
        boolean fresh = module.intake().refuse(imap.mailbox(), imap.folder(), validity, uid, size, "larger than allowed");
        if (fresh) {
            module.quarantine().hold(imap.mailbox(), IntakeLog.key(imap.mailbox().tenantId(), account.id(),
                    imap.folder(), validity, uid), Quarantine.Reason.OVERSIZED, "not fetched: " + size
                    + " bytes, more than the " + module.settings().maxMessageBytes() + " allowed", null, null, size);
        }
        return fresh;
    }

    /** Fetches mail a person released after it was too large to fetch, up to four times the limit. */
    private void refetch(UIDFolder uids, long validity) throws Exception {
        IntakeLog intake = module.intake();
        for (var request : intake.fetchRequests(account.id())) {
            if (Values.longNumber(request.data(), "uidValidity", -1) != validity
                    || !imap.folder().equals(Values.text(request.data(), "folder"))) {
                intake.finish(account.id(), request, "GONE", Map.of("detail", "the folder changed"), false);
                continue;
            }
            Message message = uids.getMessageByUID(Values.longNumber(request.data(), "uid", -1));
            if (message == null) {
                intake.finish(account.id(), request, "GONE", Map.of("detail", "no longer on the server"), false);
                continue;
            }
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            if (message.getSize() <= RELEASE_FACTOR * module.settings().maxMessageBytes()) message.writeTo(raw);
            if (raw.size() == 0 || raw.size() > RELEASE_FACTOR * module.settings().maxMessageBytes()) {
                intake.finish(account.id(), request, "REFUSED", Map.of("detail", "too large even to read as text"), false);
                continue;
            }
            intake.refetched(imap.mailbox(), request, raw.toByteArray());
        }
    }

    /** Marks or moves only deliveries that are durably placed or waiting for review. */
    private void afterIntake(Folder folder, long validity, Map<Long, Message> fetched) throws MessagingException {
        List<Message> settled = new ArrayList<>();
        for (var entry : fetched.entrySet()) {
            String key = IntakeLog.key(imap.mailbox().tenantId(), account.id(), imap.folder(), validity, entry.getKey());
            boolean done = module.intake().find(account.id(), key)
                    .map(r -> IntakeLog.DONE.equals(r.state()) && Values.text(r.data(), "outcome") != null).orElse(false);
            if (done) settled.add(entry.getValue());
        }
        if (settled.isEmpty()) return;
        Message[] messages = settled.toArray(Message[]::new);
        if ("move".equals(imap.afterIntake()) && imap.moveTo() != null) {
            Folder target = store.getFolder(imap.moveTo());
            if (!target.exists()) throw new MessagingException("The folder " + imap.moveTo() + " does not exist");
            folder.copyMessages(messages, target);
            folder.setFlags(messages, new Flags(Flags.Flag.DELETED), true);
        } else {
            folder.setFlags(messages, new Flags(Flags.Flag.SEEN), true);
        }
    }

    private static long uid(UIDFolder uids, Message m) {
        try {
            return uids.getUID(m);
        } catch (MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        try {
            store.close();
        } catch (MessagingException ignored) {
            // the connection is gone either way
        }
    }
}
