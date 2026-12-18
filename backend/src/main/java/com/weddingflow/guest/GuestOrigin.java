package com.weddingflow.guest;

/**
 * How a guest record came to exist (RSVP-4, GST-5): added by the couple, imported from CSV, or
 * named by the household as a plus-one. A plus-one moved to another household becomes
 * {@link #MANUAL} (D-38).
 */
public enum GuestOrigin {
    MANUAL, IMPORT, PLUS_ONE
}
