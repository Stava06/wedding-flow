package com.weddingflow.identity.internal.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.oidc.authentication.logout.OidcLogoutToken;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionInformation;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionRegistry;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

/**
 * Back-channel logout (D-24, LLD §9.2): called once per validated logout token (signature,
 * issuer, audience, {@code events} claim are checked by Spring Security before this runs). It
 * deletes every matching session row directly, instead of Spring Security's default, which
 * POSTs each session cookie back to the app over HTTP.
 */
final class SessionDeletingBackChannelLogoutHandler implements LogoutHandler {

    private static final Logger log = LoggerFactory.getLogger(SessionDeletingBackChannelLogoutHandler.class);

    private final OidcSessionRegistry registry;
    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    SessionDeletingBackChannelLogoutHandler(OidcSessionRegistry registry,
                                            FindByIndexNameSessionRepository<? extends Session> sessions) {
        this.registry = registry;
        this.sessions = sessions;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcLogoutToken token)) {
            return;
        }
        int deleted = 0;
        for (OidcSessionInformation session : registry.removeSessionInformation(token)) {
            sessions.deleteById(session.getSessionId());
            deleted++;
        }
        log.info("security_event=BACK_CHANNEL_LOGOUT sessions_ended={} by_sid={}", deleted, token.getSessionId() != null);
    }
}
