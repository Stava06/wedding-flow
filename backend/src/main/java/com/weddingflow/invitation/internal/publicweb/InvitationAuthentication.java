package com.weddingflow.invitation.internal.publicweb;

import java.util.List;

import org.springframework.security.authentication.AbstractAuthenticationToken;

import com.weddingflow.invitation.internal.app.InvitationPrincipal;

/**
 * The public chain's authentication (LLD §9.3): a resolved guest link. Held in the request only
 * (STATELESS, request-attribute repository); carries ids, never the token.
 */
final class InvitationAuthentication extends AbstractAuthenticationToken {

    private final InvitationPrincipal principal;

    InvitationAuthentication(InvitationPrincipal principal) {
        super(List.of());
        this.principal = principal;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public InvitationPrincipal getPrincipal() {
        return principal;
    }
}
