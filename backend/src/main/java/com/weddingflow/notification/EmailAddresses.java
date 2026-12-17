package com.weddingflow.notification;

import java.util.Objects;

/**
 * The address check the queue applies to recipients and {@code Reply-To}: a single mailbox
 * ({@code local@domain}, at most 320 characters) without whitespace, control characters or list
 * separators, so an address can never inject a header or a second recipient. Deliverability is
 * the provider's business. Error messages never contain the address (PII).
 */
public final class EmailAddresses {

    private EmailAddresses() {
    }

    public static boolean isValid(String address) {
        if (address == null || address.length() > 320) {
            return false;
        }
        int at = address.lastIndexOf('@');
        return at > 0 && at < address.length() - 1
                && address.indexOf('@') == at
                && address.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                        || c == '<' || c == '>' || c == ',' || c == ';' || c == '"');
    }

    static void requireAddress(String address, String name) {
        Objects.requireNonNull(address, name);
        if (!isValid(address)) {
            throw new IllegalArgumentException(name + " is not a single valid email address");
        }
    }
}
