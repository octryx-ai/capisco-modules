package ai.octryx.capisco.modules.mail.parse;

/** A message beyond the parser's limits (size, parts, nesting) or one that cannot be read at all. */
public class MimeLimitException extends Exception {

    public MimeLimitException(String message) {
        super(message);
    }
}
