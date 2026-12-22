package com.weddingflow.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * The buckets of API.md §A8 built on {@link RateLimiter} after slice 7.5: W1–W5, U2, L1 and L2.
 * Each test makes one real request (which must charge the expected key), drains the rest of the
 * bucket through the bean, then checks the 429 {@code rate-limited} Problem with
 * {@code Retry-After} and that another key is unaffected. Weddings, users and addresses are unique
 * per test, so no test throttles another in the shared context.
 */
class RateLimitsIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    RateLimiter limiter;

    @Autowired
    List<EmailContentProvider> providers;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    WeddingApi api;
    User owner;
    UUID wedding;
    String path;
    String ip;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        wedding = api.createWedding(owner).id();
        path = "/api/v1/weddings/" + wedding;
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
    }

    /** W1: 20 co-owner invites a day per wedding. */
    @Test
    void memberInvitesPerWedding() throws Exception {
        assertThat(invite(path, "first@example.test").status()).isEqualTo(201);
        drain(RateLimit.W1, wedding.toString(), 19);
        assertRateLimited(invite(path, "second@example.test"), 72 * 60);

        UUID other = api.createWedding(owner).id();
        assertThat(invite("/api/v1/weddings/" + other, "second@example.test").status())
                .as("another wedding").isEqualTo(201);
    }

    /** W2: 30 send requests an hour per wedding; a replay of a stored response is free. */
    @Test
    void sendsPerWedding() throws Exception {
        api.postJson(owner, path + "/households", Map.of("displayName", "The Peretz",
                "contactEmail", "peretz@example.test"));
        String invitation = api.get(owner, path + "/invitations").body().get("items").get(0).get("id").asString();
        assertThat(send(invitation, "k1").status()).isEqualTo(202);
        assertThat(send(invitation, "k1").status()).as("replay").isEqualTo(202);
        drain(RateLimit.W2, wedding.toString(), 28);
        assertThat(send(invitation, "k2").status()).as("the replay took no token").isEqualTo(202);
        assertRateLimited(send(invitation, "k3"), 120);
        assertThat(send(invitation, "k1").status()).as("a replay still answers when empty").isEqualTo(202);
    }

    /** W3: 20 CSV uploads an hour per user. */
    @Test
    void importsPerUser() throws Exception {
        byte[] csv = "household,first_name\nThe Mizrahis,Avi\n".getBytes(StandardCharsets.UTF_8);
        assertThat(api.upload(owner, path + "/imports", csv).status()).isEqualTo(201);
        drain(RateLimit.W3, owner.id().toString(), 19);
        assertRateLimited(api.upload(owner, path + "/imports", csv), 180);

        User editor = api.signIn("editor");
        WeddingApi.addMember(wedding, editor, "EDITOR");
        assertThat(api.upload(editor, path + "/imports", csv).status()).as("another user").isEqualTo(201);
    }

    /** W4: 20 guest-list exports an hour per user. */
    @Test
    void exportsPerUser() throws Exception {
        assertThat(api.get(owner, path + "/exports/guests.csv").status()).isEqualTo(200);
        drain(RateLimit.W4, owner.id().toString(), 19);
        assertRateLimited(api.get(owner, path + "/exports/guests.csv"), 180);
        // SEAT-10: the seating-chart export shares the bucket.
        assertRateLimited(api.get(owner, path + "/exports/seating.csv"), 180);
    }

    /** W5: 300 link reveals an hour per user. */
    @Test
    void revealsPerUser() throws Exception {
        api.postJson(owner, path + "/households", Map.of("displayName", "The Peretz"));
        String invitation = api.get(owner, path + "/invitations").body().get("items").get(0).get("id").asString();
        String reveal = path + "/invitations/" + invitation + "/link";
        assertThat(api.postJson(owner, reveal, Map.of()).status()).isEqualTo(200);
        drain(RateLimit.W5, owner.id().toString(), 299);
        assertRateLimited(api.postJson(owner, reveal, Map.of()), 12);
    }

    /** W5 (D-106): personal link reveals share the user's bucket with household link reveals. */
    @Test
    void personalRevealsShareTheRevealBucket() throws Exception {
        api.postJson(owner, path + "/households", Map.of("displayName", "The Peretz",
                "guests", java.util.List.of(Map.of("firstName", "Noa"))));
        String invitation = api.get(owner, path + "/invitations").body().get("items").get(0).get("id").asString();
        String noa = api.get(owner, path + "/guests").body().get("items").get(0).get("id").asString();
        assertThat(api.putJson(owner, path + "/invitations/" + invitation + "/personal-links",
                Map.of("enabled", true)).status()).isEqualTo(200);
        String reveal = path + "/invitations/" + invitation + "/personal/" + noa + "/link";
        assertThat(api.postJson(owner, reveal, Map.of()).status()).isEqualTo(200);
        drain(RateLimit.W5, owner.id().toString(), 299);
        assertRateLimited(api.postJson(owner, reveal, Map.of()), 12);
    }

    /**
     * U2: 10 failed acceptances per user and per IP, then every attempt from that user or that
     * address gets 429, so the generic invalid-invite can't be used as an oracle.
     */
    @Test
    void inviteAcceptanceFailuresPerUserAndPerAddress() throws Exception {
        User guesser = api.signIn("guesser");
        for (int i = 0; i < 10; i++) {
            Response failed = accept(guesser, ip, "A".repeat(42) + i);
            assertThat(failed.status()).isEqualTo(404);
            assertThat(failed.problem()).isEqualTo("invalid-invite");
        }
        assertRateLimited(accept(guesser, ip, "B".repeat(43)), 360);
        assertRateLimited(accept(guesser, "10.250.9.9", "B".repeat(43)), 360);   // per user
        assertRateLimited(accept(api.signIn("neighbour"), ip, "B".repeat(43)), 360);   // per address
        assertThat(accept(api.signIn("stranger"), "10.250.9.10", "B".repeat(43)).status())
                .as("another user on another address").isEqualTo(404);
    }

    /**
     * U2 under concurrency: 30 simultaneous failing attempts from one user and address. Every
     * attempt reserves its token atomically, so exactly 10 get the 404 and the rest 429.
     */
    @Test
    void concurrentAcceptanceFailuresNeverExceedTheBudget() throws Exception {
        User guesser = api.signIn("racer");
        int attempts = 30;
        CyclicBarrier start = new CyclicBarrier(attempts);
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        List<Integer> statuses = new ArrayList<>();
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < attempts; i++) {
                String token = "C".repeat(41) + String.format("%02d", i);
                results.add(pool.submit(() -> {
                    start.await();
                    return accept(guesser, ip, token).status();
                }));
            }
            for (Future<Integer> result : results) {
                statuses.add(result.get());
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(statuses).filteredOn(s -> s == 404).hasSize(10);
        assertThat(statuses).filteredOn(s -> s == 429).hasSize(attempts - 10);
    }

    /** U2: a successful acceptance gives its reserved token back. */
    @Test
    void aSuccessfulAcceptanceCostsNoFailureToken() throws Exception {
        User partner = api.signIn("partner");
        Response invite = invite(path, partner.email());
        assertThat(invite.status()).isEqualTo(201);
        drain(RateLimit.U2, "user:" + partner.id(), 9);
        assertThat(accept(partner, ip, inviteToken(invite.id())).status()).isEqualTo(200);
        assertThat(limiter.peek(RateLimit.U2, "user:" + partner.id()).allowed()).as("still one left").isTrue();
    }

    /**
     * U1: 600 requests per user, ten back per second, on every authenticated /api/v1/** request.
     * The bucket refills while the test runs, so it is drained to empty right before each try.
     */
    @Test
    void requestsPerUser() throws Exception {
        User busy = api.signIn("busy");
        Response refused = null;
        for (int attempt = 0; attempt < 5 && (refused == null || refused.status() != 429); attempt++) {
            while (limiter.tryConsume(RateLimit.U1, busy.id().toString()).allowed()) {
                // drain
            }
            refused = api.get(busy, "/api/v1/users/me");
        }
        assertRateLimited(refused, 1);
        assertThat(api.get(owner, "/api/v1/users/me").status()).as("another user").isEqualTo(200);
    }

    /** L1: 20 login starts per IP. */
    @Test
    void loginStartsPerAddress() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertThat(anonymousGet("/oauth2/authorization/keycloak", ip).getStatus()).isEqualTo(302);
        }
        MockHttpServletResponse refused = anonymousGet("/oauth2/authorization/keycloak", ip);
        assertAnonymousRateLimited(refused);
        assertThat(refused.getCookie("__Host-SESSION")).as("no pre-auth session for a refused start").isNull();
        assertThat(anonymousGet("/oauth2/authorization/keycloak", "10.250.9.11").getStatus())
                .as("another address").isEqualTo(302);
    }

    /** L2: 20 login callbacks per IP, counted apart from the starts. */
    @Test
    void loginCallbacksPerAddress() throws Exception {
        String callback = "/login/oauth2/code/keycloak?code=unknown&state=forged";
        for (int i = 0; i < 20; i++) {
            assertThat(anonymousGet(callback, ip).getStatus()).isNotEqualTo(429);
        }
        assertAnonymousRateLimited(anonymousGet(callback, ip));
        assertThat(anonymousGet("/oauth2/authorization/keycloak", ip).getStatus())
                .as("L1 is a separate bucket").isEqualTo(302);
    }

    private void drain(RateLimit limit, String key, int tokens) {
        for (int i = 0; i < tokens; i++) {
            assertThat(limiter.tryConsume(limit, key).allowed()).as("token %d of %s", i, limit).isTrue();
        }
    }

    private static void assertRateLimited(Response response, long maxRetryAfter) {
        assertThat(response.status()).isEqualTo(429);
        assertThat(response.problem()).isEqualTo("rate-limited");
        assertThat(response.body().get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(Long.parseLong(response.raw().getHeader("Retry-After"))).isBetween(1L, maxRetryAfter);
    }

    private void assertAnonymousRateLimited(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(json.readTree(response.getContentAsString()).get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(Long.parseLong(response.getHeader("Retry-After"))).isBetween(1L, 6L);
    }

    private Response invite(String weddingPath, String email) throws Exception {
        return api.postJson(owner, weddingPath + "/member-invites", Map.of("email", email, "role", "EDITOR"));
    }

    private Response send(String invitation, String key) throws Exception {
        return api.postJson(owner, path + "/invitations/send", Map.of("invitationIds", List.of(invitation)),
                Map.of("Idempotency-Key", key + "-" + wedding));
    }

    private Response accept(User user, String address, String token) throws Exception {
        return api.perform(user, api.unsafe(post("/api/v1/member-invites/acceptance"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("token", token)))
                .with(r -> {
                    r.setRemoteAddr(address);
                    return r;
                }));
    }

    private MockHttpServletResponse anonymousGet(String url, String address) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.get(url).with(r -> {
            r.setRemoteAddr(address);
            return r;
        })).andReturn().getResponse();
    }

    /** The invite's token, from its rendered email (as DocumentedStatusIT does). */
    private String inviteToken(UUID invite) {
        EmailContentProvider provider = providers.stream().filter(p -> p.kinds().contains(EmailKind.MEMBER_INVITE))
                .findFirst().orElseThrow();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        RenderOutcome outcome = tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> provider.render(
                new RenderRequest(WeddingId.of(wedding), EmailKind.MEMBER_INVITE, invite, OptionalLong.empty(),
                        Locale.ENGLISH))));
        String text = ((RenderOutcome.Render) outcome).text();
        int at = text.indexOf("/invite#") + "/invite#".length();
        return text.substring(at, at + 43);
    }
}
