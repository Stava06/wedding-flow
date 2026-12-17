package com.weddingflow.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A minimal OIDC provider for integration tests, standing in for Keycloak's realm
 * {@code weddingflow}: the JWKS and token endpoints at Keycloak's paths, ID tokens and logout
 * tokens signed with a per-JVM RSA key. The token endpoint checks the client's Basic
 * credentials, the one-time code and the PKCE S256 verifier, so a login that passes here
 * exercised the real authorization-code + PKCE exchange of Spring Security.
 */
public final class FakeOidcProvider {

    public static final String CLIENT_ID = "weddingflow-bff";
    public static final String CLIENT_SECRET = "test-client-secret-" + UUID.randomUUID();
    private static final String REALM_PATH = "/realms/weddingflow";

    private static final FakeOidcProvider INSTANCE = start();

    private final HttpServer server;
    private final RSAKey key;
    private final Map<String, PendingCode> codes = new ConcurrentHashMap<>();
    private final AtomicInteger tokenRequests = new AtomicInteger();

    private record PendingCode(String codeChallenge, String redirectUri, Map<String, Object> idTokenClaims) { }

    private FakeOidcProvider(HttpServer server, RSAKey key) {
        this.server = server;
        this.key = key;
    }

    public static FakeOidcProvider get() {
        return INSTANCE;
    }

    private static FakeOidcProvider start() {
        try {
            RSAKey key = new RSAKeyGenerator(2048).keyID("test-key").generate();
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            FakeOidcProvider provider = new FakeOidcProvider(server, key);
            server.createContext(REALM_PATH + "/protocol/openid-connect/certs", provider::jwks);
            server.createContext(REALM_PATH + "/protocol/openid-connect/token", provider::token);
            server.start();
            return provider;
        } catch (IOException | JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + REALM_PATH;
    }

    public String authorizationEndpoint() {
        return issuer() + "/protocol/openid-connect/auth";
    }

    public String endSessionEndpoint() {
        return issuer() + "/protocol/openid-connect/logout";
    }

    public int tokenRequests() {
        return tokenRequests.get();
    }

    /** The provider's side of a login: remember the code it "redirects" back with. */
    public void issueCode(String code, String codeChallenge, String redirectUri, Map<String, Object> idTokenClaims) {
        codes.put(code, new PendingCode(codeChallenge, redirectUri, idTokenClaims));
    }

    /** ID token claims for a user; {@code nonce} must be the one from the authorization request. */
    public Map<String, Object> idTokenClaims(String subject, String sid, String nonce, String email, String name) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("sub", subject);
        claims.put("sid", sid);
        claims.put("nonce", nonce);
        claims.put("email", email);
        claims.put("email_verified", true);
        claims.put("name", name);
        claims.put("locale", "en");
        return claims;
    }

    public String signIdToken(Map<String, Object> claims) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer())
                .audience(CLIENT_ID)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)))
                .claim("azp", CLIENT_ID);
        claims.forEach(builder::claim);
        return sign(builder.build(), null);
    }

    /** OIDC Back-Channel Logout 1.0 §2.4 logout token; {@code sid} may be null (logout by subject). */
    public String signLogoutToken(String subject, String sid) {
        return signLogoutToken(subject, sid, issuer(), key);
    }

    /** A logout token signed with a key the app doesn't trust. */
    public String signLogoutTokenWithForeignKey(String subject, String sid) {
        try {
            return signLogoutToken(subject, sid, issuer(), new RSAKeyGenerator(2048).keyID("test-key").generate());
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A valid logout token for {@code subject} with one claim changed: {@code value == null}
     * removes the claim. For the validation negative tests.
     */
    public String signLogoutTokenWith(String subject, String claim, Object value) {
        JWTClaimsSet valid = JWTClaimsSetHolder.parse(signLogoutToken(subject, null));
        Map<String, Object> claims = new HashMap<>(valid.getClaims());
        if (value == null) {
            claims.remove(claim);
        } else {
            claims.put(claim, value);
        }
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
        claims.forEach((name, v) -> builder.claim(name, v instanceof Date date ? date : v));
        return sign(builder.build(), new JOSEObjectType("logout+jwt"), key);
    }

    private static final class JWTClaimsSetHolder {
        static JWTClaimsSet parse(String jwt) {
            try {
                return SignedJWT.parse(jwt).getJWTClaimsSet();
            } catch (java.text.ParseException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private String signLogoutToken(String subject, String sid, String issuer, RSAKey signingKey) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(CLIENT_ID)
                .subject(subject)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(120)))
                .jwtID(UUID.randomUUID().toString())
                .claim("events", Map.of("http://schemas.openid.net/event/backchannel-logout", Map.of()));
        if (sid != null) {
            builder.claim("sid", sid);
        }
        return sign(builder.build(), new JOSEObjectType("logout+jwt"), signingKey);
    }

    private String sign(JWTClaimsSet claims, JOSEObjectType type) {
        return sign(claims, type, key);
    }

    private static String sign(JWTClaimsSet claims, JOSEObjectType type, RSAKey signingKey) {
        try {
            JWSHeader.Builder header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID());
            if (type != null) {
                header.type(type);
            }
            SignedJWT jwt = new SignedJWT(header.build(), claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- endpoints ----------------------------------------------------------------------------

    private void jwks(HttpExchange exchange) throws IOException {
        respond(exchange, 200, new JWKSet(key.toPublicJWK()).toString());
    }

    private void token(HttpExchange exchange) throws IOException {
        tokenRequests.incrementAndGet();
        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString(
                (CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
        if (!expectedAuth.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
            respond(exchange, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        Map<String, String> form = form(exchange.getRequestBody());
        PendingCode pending = codes.remove(form.getOrDefault("code", ""));
        if (pending == null
                || !"authorization_code".equals(form.get("grant_type"))
                || !pending.redirectUri().equals(form.get("redirect_uri"))
                || !pending.codeChallenge().equals(s256(form.getOrDefault("code_verifier", "")))) {
            respond(exchange, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        String idToken = signIdToken(pending.idTokenClaims());
        respond(exchange, 200, """
                {"access_token":"%s","token_type":"Bearer","expires_in":300,"refresh_token":"%s",
                 "id_token":"%s","scope":"openid profile email"}
                """.formatted(ACCESS_TOKEN_PREFIX + UUID.randomUUID(), REFRESH_TOKEN_PREFIX + UUID.randomUUID(), idToken));
    }

    /** Recognisable token values, so tests can prove they are stored nowhere (spike S6). */
    public static final String ACCESS_TOKEN_PREFIX = "fake-access-token-";
    public static final String REFRESH_TOKEN_PREFIX = "fake-refresh-token-";

    private static Map<String, String> form(InputStream body) throws IOException {
        Map<String, String> form = new HashMap<>();
        String text = new String(body.readAllBytes(), StandardCharsets.UTF_8);
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                form.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return form;
    }

    public static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().put("Content-Type", List.of("application/json"));
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
