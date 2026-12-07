package ai.octryx.capisco.modules.mail.parse;

/**
 * What kind of mail arrived, decided before threading. Only {@link #PERSONAL} mail starts workflows; automatic and
 * bulk mail is attached where it belongs but never answered, and a delivery report updates the sent message.
 */
public enum MailClass {
    PERSONAL, AUTOMATIC, BULK, DELIVERY_REPORT;

    public boolean automatic() {
        return this != PERSONAL;
    }
}
