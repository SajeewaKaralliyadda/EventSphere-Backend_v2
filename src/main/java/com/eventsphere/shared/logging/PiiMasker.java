package com.eventsphere.shared.logging;

import java.util.regex.Pattern;

/**
 * RSK-06 (Information Disclosure) — secure logging.
 *
 * <p>Masks personal and sensitive data before it is written to any log sink, so that
 * e-mail addresses, authentication tokens, Stripe identifiers and phone numbers never
 * appear in container stdout or shipped logs (OWASP A09 / CWE-532).
 *
 * <p>This is a pure, side-effect-free utility so it can be unit tested in isolation and
 * reused by {@link PiiMaskingConverter} (the Logback hook) and anywhere else that needs
 * to render a value safely.
 */
public final class PiiMasker {

    private PiiMasker() {
    }

    // k***@domain.com — keep the first character of the local part and the full domain.
    private static final Pattern EMAIL = Pattern.compile(
            "([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})");

    // JSON Web Tokens: header.payload(.signature) in base64url, starting with the "eyJ" header.
    private static final Pattern JWT = Pattern.compile(
            "eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)?");

    // Stripe object identifiers: pi_, cs_, ch_, re_, cus_, sub_, pm_, seti_, tok_, src_, evt_, sk_, rk_.
    // The optional middle group absorbs test/live mode markers, e.g. cs_test_<random>.
    private static final Pattern STRIPE_ID = Pattern.compile(
            "\\b((?:pi|cs|ch|re|cus|sub|pm|seti|tok|src|evt|sk|rk)_)(?:[A-Za-z0-9]+_)?[A-Za-z0-9]{6,}");

    // International phone numbers (leading '+' required to avoid masking dates/ids/timestamps).
    private static final Pattern PHONE = Pattern.compile(
            "\\+\\d[\\d\\s().-]{6,}\\d");

    /**
     * Returns {@code raw} with every recognised piece of PII or secret material masked.
     * Returns the input unchanged when it is {@code null} or contains nothing sensitive.
     */
    public static String mask(String raw) {
        if (raw == null || raw.isEmpty()) {
            return raw;
        }
        String masked = JWT.matcher(raw).replaceAll("***JWT***");
        masked = STRIPE_ID.matcher(masked).replaceAll("$1***");
        masked = EMAIL.matcher(masked).replaceAll("$1***@$2");
        masked = PHONE.matcher(masked).replaceAll("***PHONE***");
        return masked;
    }
}
