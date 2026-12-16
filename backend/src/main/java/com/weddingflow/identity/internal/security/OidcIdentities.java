package com.weddingflow.identity.internal.security;

import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import com.weddingflow.identity.internal.domain.OidcIdentity;

/** Maps the validated ID token of an {@link OidcUser} to the domain {@link OidcIdentity}. */
final class OidcIdentities {

    private OidcIdentities() {
    }

    static OidcIdentity from(OidcUser user) {
        var idToken = user.getIdToken();
        return OidcIdentity.fromClaims(
                idToken.getIssuer() == null ? null : idToken.getIssuer().toString(),
                idToken.getSubject(),
                idToken.getEmail(),
                idToken.getEmailVerified(),
                idToken.getFullName(),
                idToken.getLocale());
    }
}
