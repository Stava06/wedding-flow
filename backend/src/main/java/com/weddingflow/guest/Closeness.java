package com.weddingflow.guest;

/** D-116: how close the guest is to the couple; orders family tables by distance to the couple's table. */
public enum Closeness {
    IMMEDIATE, EXTENDED, ACQUAINTANCE;

    /** Closer first; {@code null} (not set) after every value. */
    public static int rank(Closeness closeness) {
        return closeness == null ? values().length : closeness.ordinal();
    }
}
