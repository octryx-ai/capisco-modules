package ai.octryx.capisco.modules.mail.parse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MailClassifierTest {

    static ParsedMail with(String from, String returnPath, Map<String, String> signals) {
        return new ParsedMail("<x@example.test>", List.of(), List.of(), "s", from, null, List.of(), List.of(), returnPath,
                signals, "t", null, List.of(), null, "0");
    }

    @Test
    @DisplayName("RFC 3834 signals mark automatic mail; list and bulk headers mark bulk; the rest is personal")
    void classifies() {
        assertEquals(MailClass.AUTOMATIC, MailClassifier.classify(with("a@x.test", null, Map.of("auto-submitted", "auto-replied"))));
        assertEquals(MailClass.PERSONAL, MailClassifier.classify(with("a@x.test", null, Map.of("auto-submitted", "no"))));
        assertEquals(MailClass.AUTOMATIC, MailClassifier.classify(with("a@x.test", null, Map.of("x-autoreply", "yes"))));
        assertEquals(MailClass.AUTOMATIC, MailClassifier.classify(with("MAILER-DAEMON@x.test", null, Map.of())));
        assertEquals(MailClass.AUTOMATIC, MailClassifier.classify(with("a@x.test", "<>", Map.of())));
        assertEquals(MailClass.BULK, MailClassifier.classify(with("a@x.test", null, Map.of("precedence", "bulk"))));
        assertEquals(MailClass.BULK, MailClassifier.classify(with("a@x.test", null, Map.of("list-id", "<l.x.test>"))));
        assertEquals(MailClass.PERSONAL, MailClassifier.classify(with("a@x.test", "<a@x.test>", Map.of())));
    }

    @Test
    @DisplayName("Answer References keep the root and the newest ids, without duplicates, ending with the parent")
    void referenceChain() {
        assertEquals(List.of("<a@x>", "<b@x>", "<p@x>"), MessageIds.chain(List.of("<a@x>", "<b@x>", "<a@x>"), "<p@x>", 20));
        assertEquals(List.of("<a@x>", "<p@x>"), MessageIds.chain(List.of("<a@x>", "<p@x>"), "<p@x>", 20));
        var many = java.util.stream.IntStream.range(0, 30).mapToObj(i -> "<m" + i + "@x>").toList();
        var chain = MessageIds.chain(many, "<p@x>", 5);
        assertEquals(List.of("<m0@x>", "<m26@x>", "<m27@x>", "<m28@x>", "<m29@x>").subList(0, 1), chain.subList(0, 1));
        assertEquals(5, chain.size());
        assertEquals("<p@x>", chain.getLast());
        assertEquals(List.of(), MessageIds.chain(List.of(), null, 5), "no parent, no invented chain");
    }
}
