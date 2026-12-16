package com.weddingflow.identity.internal.security;

/** Session attributes owned by the BFF (LLD §6.1, §9.1). */
final class SessionAttributes {

    /** The internal user id (UUID string); also the per-session "provisioned" flag (ADR-004 §5). */
    static final String USER_ID = "WF_USER_ID";

    /** Login time in epoch milliseconds, for the 7-day absolute lifetime (D-24). */
    static final String AUTH_TIME = "WF_AUTH_TIME";

    private SessionAttributes() {
    }
}
