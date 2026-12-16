package com.weddingflow.identity;

import java.util.Objects;

/** The OIDC identity key {@code (iss, sub)} (HLD §7.1): pseudonymous, never the email. */
public record OidcSubject(String issuer, String subject) {

    public OidcSubject {
        Objects.requireNonNull(issuer, "issuer");
        Objects.requireNonNull(subject, "subject");
    }
}
