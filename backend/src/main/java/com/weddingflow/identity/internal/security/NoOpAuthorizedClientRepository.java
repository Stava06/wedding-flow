package com.weddingflow.identity.internal.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

/**
 * Drops the authorized client after login (ADR-004 §2, LLD §9.1, spike S6): the app never calls
 * a downstream API with the user's token, so no access or refresh token is kept anywhere, in
 * particular not in {@code platform.spring_session_attributes}. The session keeps only the
 * {@code SecurityContext} with the {@code OidcUser} (ID token for {@code id_token_hint}, {@code sid}
 * for back-channel logout).
 */
final class NoOpAuthorizedClientRepository implements OAuth2AuthorizedClientRepository {

    @Override
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String clientRegistrationId,
            Authentication principal, HttpServletRequest request) {
        return null;
    }

    @Override
    public void saveAuthorizedClient(OAuth2AuthorizedClient authorizedClient, Authentication principal,
            HttpServletRequest request, HttpServletResponse response) {
        // intentionally empty
    }

    @Override
    public void removeAuthorizedClient(String clientRegistrationId, Authentication principal,
            HttpServletRequest request, HttpServletResponse response) {
        // intentionally empty
    }
}
