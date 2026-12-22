package com.weddingflow.invitation.internal.publicweb;

import java.io.IOException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import com.weddingflow.invitation.internal.app.InvitationPrincipal;
import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.platform.ratelimit.ClientAddress;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.ratelimit.TokenBuckets.Decision;
import com.weddingflow.platform.web.BoundedBodyRequest;
import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;

/**
 * The public chain's gate (LLD §9.3, API.md §A8, RSVP-7, US-04): rate limits, then the guest
 * token from {@code Authorization: Invitation <43 base64url chars>} (D-22).
 * <ol>
 *   <li>P1: per client, every request;</li>
 *   <li>the body limit (32 KB, THREAT_MODEL TM-D1) on the bytes received, whatever
 *       {@code Content-Length} says ({@link BoundedBodyRequest});</li>
 *   <li>the header parsed and the token resolved by its hash ({@link RsvpService#resolve});</li>
 *   <li>any failure charges P2 for the client: the generic 404 {@code invalid-invitation} while
 *       the client's P2 bucket had a token, 429 once it is empty. A <b>valid</b> link is never
 *       refused by P2, so guests sharing one carrier-grade NAT address aren't locked out by
 *       somebody else's stale links (PR #60 review); enumeration is still refused at P2's rate and
 *       a 256-bit token makes guessing hopeless anyway;</li>
 *   <li>P3 per link, and P4 per link for {@code PUT};</li>
 *   <li>after the request, a 404 from the service (revoked or regenerated in between, the wedding
 *       no longer {@code PLANNING}) charges P2 too, so the bucket doesn't tell causes apart.</li>
 * </ol>
 * The token never reaches a log, an exception or the security context; the client key is
 * {@link ClientAddress#key} (IPv6 aggregated to its /64), the link key is the (personal, D-106) invitation id and
 * generation (one per live token).
 */
final class InvitationTokenFilter extends OncePerRequestFilter {

    static final Pattern HEADER = Pattern.compile("^Invitation ([A-Za-z0-9_-]{43})$");
    static final int MAX_BODY = 32 * 1024;

    private final RsvpService rsvp;
    private final RateLimiter limits;
    private final ProblemResponseWriter problems;
    private final SecurityContextRepository contexts;

    InvitationTokenFilter(RsvpService rsvp, RateLimiter limits, ProblemResponseWriter problems,
                          SecurityContextRepository contexts) {
        this.rsvp = rsvp;
        this.limits = limits;
        this.problems = problems;
        this.contexts = contexts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest original, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String client = ClientAddress.key(original.getRemoteAddr());
        if (refused(limits.tryConsume(RateLimit.P1, client), original, response)) {
            return;
        }
        Optional<HttpServletRequest> bounded = BoundedBodyRequest.of(original, MAX_BODY);
        if (bounded.isEmpty()) {
            problems.write(original, response, ProblemType.PAYLOAD_TOO_LARGE, "The request is too large.");
            return;
        }
        HttpServletRequest request = bounded.get();
        Optional<InvitationPrincipal> principal = Optional.ofNullable(request.getHeader(HttpHeaders.AUTHORIZATION))
                .map(HEADER::matcher)
                .filter(Matcher::matches)
                .flatMap(m -> rsvp.resolve(m.group(1)));
        if (principal.isEmpty()) {
            if (!refused(limits.tryConsume(RateLimit.P2, client), request, response)) {
                problems.write(request, response, ProblemType.INVALID_INVITATION, RsvpService.INVALID_DETAIL);
            }
            return;
        }
        String link = principal.get().linkKey();
        if (refused(limits.tryConsume(RateLimit.P3, link), request, response)
                || ("PUT".equals(request.getMethod())
                    && refused(limits.tryConsume(RateLimit.P4, link), request, response))) {
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new InvitationAuthentication(principal.get()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        chain.doFilter(request, response);
        if (response.getStatus() == HttpServletResponse.SC_NOT_FOUND) {
            limits.tryConsume(RateLimit.P2, client);
        }
    }

    private boolean refused(Decision decision, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (decision.allowed()) {
            return false;
        }
        problems.writeRateLimited(request, response, decision.retryAfterSeconds());
        return true;
    }
}
