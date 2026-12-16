package com.weddingflow.shared;

/** A member's role in one wedding (LLD §2.1). Ordered from least to most privileged. */
public enum WeddingRole {
    VIEWER, EDITOR, OWNER;

    public boolean atLeast(WeddingRole required) {
        return compareTo(required) >= 0;
    }
}
