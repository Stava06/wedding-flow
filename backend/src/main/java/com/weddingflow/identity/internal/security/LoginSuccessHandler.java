package com.weddingflow.identity.internal.security;

import java.io.IOException;
import java.time.Clock;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.WebAttributes;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

import com.weddingflow.identity.internal.app.UserProvisioning;
import com.weddingflow.shared.UserId;

/**
 * After a successful OIDC login (LLD §6.1): record the login time (D-24 absolute lifetime),
 * provision the user and remember the user id in the session, then redirect to the fixed
 * {@code /app} (API.md §A14: no redirect parameter, so no open redirect, AT-16).
 *
 * <p>If provisioning fails here (for example a database hiccup), the login still completes and
 * {@link ProvisioningFilter} provisions on the session's next request (ADR-004 §5).
 */
final class LoginSuccessHandler implements AuthenticationSuccessHandler {

    static final String POST_LOGIN_TARGET = "/app";

    private static final Logger log = LoggerFactory.getLogger(LoginSuccessHandler.class);

    private final UserProvisioning provisioning;
    private final Clock clock;
    private final RedirectStrategy redirectStrategy = new DefaultRedirectStrategy();

    LoginSuccessHandler(UserProvisioning provisioning, Clock clock) {
        this.provisioning = provisioning;
        this.clock = clock;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        HttpSession session = request.getSession();
        session.setAttribute(SessionAttributes.AUTH_TIME, clock.millis());
        // The session id was rotated but its attributes kept: never keep a previous user's id.
        session.removeAttribute(SessionAttributes.USER_ID);
        session.removeAttribute(WebAttributes.AUTHENTICATION_EXCEPTION);
        if (authentication.getPrincipal() instanceof OidcUser user) {
            try {
                UserId id = provisioning.ensureProvisioned(OidcIdentities.from(user));
                session.setAttribute(SessionAttributes.USER_ID, id.value().toString());
            } catch (RuntimeException e) {
                log.warn("Provisioning at login failed; it is retried on the next request", e);
            }
        }
        redirectStrategy.sendRedirect(request, response, POST_LOGIN_TARGET);
    }
}
