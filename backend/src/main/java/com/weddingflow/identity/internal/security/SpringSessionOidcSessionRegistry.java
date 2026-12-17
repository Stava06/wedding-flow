package com.weddingflow.identity.internal.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionInformation;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionRegistry;
import org.springframework.security.oauth2.client.oidc.authentication.logout.OidcLogoutToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/**
 * OIDC session registry backed by Spring Session JDBC (LLD §9.2, D-24). Nothing is stored: the
 * link between a provider session and the app sessions is derived on demand from
 * {@code platform.spring_session}'s principal index ({@code principal_name} = {@code sub}),
 * filtered by issuer and, when the logout token has one, by the ID token's {@code sid}. So no
 * link is lost on restart and no extra table is needed.
 */
@Component
class SpringSessionOidcSessionRegistry implements OidcSessionRegistry {

    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    SpringSessionOidcSessionRegistry(FindByIndexNameSessionRepository<? extends Session> sessions) {
        this.sessions = sessions;
    }

    @Override
    public void saveSessionInformation(OidcSessionInformation info) {
        // derivable from the session store: nothing to save
    }

    @Override
    public OidcSessionInformation removeSessionInformation(String clientSessionId) {
        return null;   // session ends are handled by the session store itself
    }

    @Override
    public Iterable<OidcSessionInformation> removeSessionInformation(OidcLogoutToken logoutToken) {
        Map<String, ? extends Session> candidates = sessions.findByPrincipalName(logoutToken.getSubject());
        String issuer = logoutToken.getIssuer() == null ? null : logoutToken.getIssuer().toString();
        String sid = logoutToken.getSessionId();
        List<OidcSessionInformation> matches = new ArrayList<>();
        candidates.forEach((id, session) -> {
            Object attribute = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
            if (attribute instanceof SecurityContext context
                    && context.getAuthentication() instanceof OAuth2AuthenticationToken token
                    && token.getPrincipal() instanceof OidcUser user
                    && user.getIdToken().getIssuer() != null
                    && Objects.equals(user.getIdToken().getIssuer().toString(), issuer)
                    && (sid == null || sid.equals(user.getIdToken().getClaimAsString("sid")))) {
                matches.add(new OidcSessionInformation(id, Map.of(), user));
            }
        });
        return matches;
    }
}
