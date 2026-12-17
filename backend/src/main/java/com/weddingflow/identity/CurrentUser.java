package com.weddingflow.identity;

import java.util.Locale;
import java.util.Optional;

import com.weddingflow.shared.UserId;

/** The signed-in user of the current request (LLD §3.1). */
public interface CurrentUser {

    UserId id();

    OidcSubject subject();

    /** Lower-cased, and only if the ID token says {@code email_verified}. */
    Optional<String> verifiedEmail();

    /** {@code Optional} rather than LLD §3.1's {@code String}: the {@code name} claim may be absent. */
    Optional<String> displayName();

    Locale locale();
}
