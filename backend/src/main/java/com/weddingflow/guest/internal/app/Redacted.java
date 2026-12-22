package com.weddingflow.guest.internal.app;

/** {@code toString} help for records that hold personal data (HLD §9.1): whether a value is set, never the value. */
final class Redacted {

    private Redacted() {
    }

    static String mark(String value) {
        return value == null ? "null" : value.isBlank() ? "[blank]" : "[redacted]";
    }
}
