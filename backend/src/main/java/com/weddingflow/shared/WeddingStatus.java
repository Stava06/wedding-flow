package com.weddingflow.shared;

/** Wedding lifecycle states (LLD §2.1, §5.1). */
public enum WeddingStatus {
    PLANNING, COMPLETED, ARCHIVED, CANCELLED;

    /** {@code ARCHIVED} (WED-4) and {@code CANCELLED} (D-37) weddings reject {@code WRITE} intents. */
    public boolean isReadOnly() {
        return this == ARCHIVED || this == CANCELLED;
    }
}
