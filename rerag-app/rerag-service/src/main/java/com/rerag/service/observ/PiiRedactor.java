package com.rerag.service.observ;

import java.util.regex.Pattern;

/**
 * Shared masking rules for user-facing free text. Mainland mobile numbers, 15/18 digit ID cards
 * and e-mail addresses are replaced by fixed markers. E-mail is masked first so a phone-like local
 * part cannot be redacted separately and leave a broken address marker; ID cards are tried before
 * mobiles so an 18-digit value is never partially matched as a mobile. Digit runs are matched only
 * on ASCII alphanumeric boundaries, so an identifier such as {@code ORDER13800138000X} or a longer
 * ordinary number is not partially redacted as a mobile. Mobiles accept an optional {@code +86}
 * (or {@code 86}) prefix and common space/hyphen separators such as {@code 138-0013-8000} or
 * {@code +86 138 0013 8000}.
 *
 * <p>The redaction is idempotent: applying it to already masked text leaves the markers intact.
 */
public final class PiiRedactor {

    public static final String EMAIL_MASK = "[邮箱]";
    public static final String ID_CARD_MASK = "[证件号]";
    public static final String MOBILE_MASK = "[手机号]";

    private static final Pattern EMAIL = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"
                    + "(?![A-Za-z0-9.-])");
    private static final Pattern ID_CARD_18 = Pattern.compile(
            "(?<![0-9A-Za-z])[1-9]\\d{5}(?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])"
                    + "(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?![0-9A-Za-z])");
    private static final Pattern ID_CARD_15 = Pattern.compile(
            "(?<![0-9A-Za-z])[1-9]\\d{5}\\d{2}(?:0[1-9]|1[0-2])"
                    + "(?:0[1-9]|[12]\\d|3[01])\\d{3}(?![0-9A-Za-z])");
    private static final Pattern MOBILE = Pattern.compile(
            "(?<![0-9A-Za-z])(?:\\+?86[ -]?)?1[3-9]\\d(?:[ -]?\\d{4}){2}(?![0-9A-Za-z])");

    private PiiRedactor() {
    }

    /** Masks the supported PII forms; null becomes an empty string. */
    public static String redact(String value) {
        if (value == null) {
            return "";
        }
        String redacted = EMAIL.matcher(value).replaceAll(EMAIL_MASK);
        redacted = ID_CARD_18.matcher(redacted).replaceAll(ID_CARD_MASK);
        redacted = ID_CARD_15.matcher(redacted).replaceAll(ID_CARD_MASK);
        return MOBILE.matcher(redacted).replaceAll(MOBILE_MASK);
    }
}
