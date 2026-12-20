package com.weddingflow.invitation.internal.publicweb;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HexFormat;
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
import com.weddingflow.platform.ratelimit.TokenBuckets;
import com.weddingflow.platform.ratelimit.TokenBuckets.Decision;
import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;

/**
 * The public chain's gate (LLD §9.3, API.md §A8, RSVP-7, US-04): rate limits, then the guest
 * token from {@code Authorization: Invitation <43 base64url chars>} (D-22).
 * <ol>
 *   <li>P2: while the client's failed-lookup bucket is empty, every request gets 429;</li>
 *   <li>P1: per client, every request;</li>
 *   <li>the body limit (32 KB, THREAT_MODEL TM-D1) by {@code Content-Length};</li>
 *   <li>the header parsed and the token resolved by its hash ({@link RsvpService#resolve}); any
 *       failure → the generic 404 {@code invalid-invitation} and P2 is charged;</li>
 *   <li>P3 per link, and P4 per link for {@code PUT};</li>
 *   <li>after the request, a 404 from the service (revoked or regenerated in between, the wedding
 *       no longer {@code PLANNING}) charges P2 too, so the bucket doesn't tell causes apart.</li>
 * </ol>
 * The token never reaches a log, an exception or the security context; the client key is the
 * address after the trusted-proxy step (IPv6 aggregated to its /64), the link key is the
 * invitation id and generation (one per live token).
 */
final class InvitationTokenFilter extends OncePerRequestFilter {

    static final Pattern HEADER = Pattern.compile("^Invitation ([A-Za-z0-9_-]{43})$");
    static final long MAX_BODY = 32 * 1024;

    private final RsvpService rsvp;
    private final PublicRateLimits limits;
    private final ProblemResponseWriter problems;
    private final SecurityContextRepository contexts;

    InvitationTokenFilter(RsvpService rsvp, PublicRateLimits limits, ProblemResponseWriter problems,
                          SecurityContextRepository contexts) {
        this.rsvp = rsvp;
        this.limits = limits;
        this.problems = problems;
        this.contexts = contexts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String client = clientKey(request.getRemoteAddr());
        if (refused(limits.failedLookups().peek(client), request, response)
                || refused(limits.perClient().tryConsume(client), request, response)) {
            return;
        }
        if (request.getContentLengthLong() > MAX_BODY) {
            problems.write(request, response, ProblemType.PAYLOAD_TOO_LARGE, "The request is too large.");
            return;
        }
        Optional<InvitationPrincipal> principal = Optional.ofNullable(request.getHeader(HttpHeaders.AUTHORIZATION))
                .map(HEADER::matcher)
                .filter(Matcher::matches)
                .flatMap(m -> rsvp.resolve(m.group(1)));
        if (principal.isEmpty()) {
            limits.failedLookups().tryConsume(client);
            problems.write(request, response, ProblemType.INVALID_INVITATION, RsvpService.INVALID_DETAIL);
            return;
        }
        String link = principal.get().invitationId() + ":" + principal.get().tokenGeneration();
        if (refused(limits.perLink().tryConsume(link), request, response)
                || ("PUT".equals(request.getMethod())
                    && refused(limits.writesPerLink().tryConsume(link), request, response))) {
            return;
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new InvitationAuthentication(principal.get()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        chain.doFilter(request, response);
        if (response.getStatus() == HttpServletResponse.SC_NOT_FOUND) {
            limits.failedLookups().tryConsume(client);
        }
    }

    private boolean refused(Decision decision, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (decision.allowed()) {
            return false;
        }
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        problems.write(request, response, ProblemType.RATE_LIMITED, "Too many requests. Please try again later.");
        return true;
    }

    /** The client's rate-limit key: the IPv4 address, or the IPv6 /64 (API.md §A8). */
    static String clientKey(String remoteAddress) {
        try {
            InetAddress address = InetAddress.ofLiteral(remoteAddress);
            if (address instanceof Inet6Address) {
                byte[] bytes = address.getAddress();
                return HexFormat.of().formatHex(bytes, 0, 8) + "/64";
            }
            return address.getHostAddress();
        } catch (IllegalArgumentException | NullPointerException e) {
            return String.valueOf(remoteAddress);
        }
    }
}
