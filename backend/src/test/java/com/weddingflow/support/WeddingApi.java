package com.weddingflow.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.Cookie;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;


/**
 * A small client for the wedding endpoints in integration tests. Each {@link User} signs in
 * through {@code oidcLogin()} (the session principal the BFF would hold; provisioning runs on the
 * first request), and every unsafe request carries the real double-submit CSRF pair: the
 * {@code __Host-XSRF-TOKEN} cookie the server handed out, echoed in {@code X-XSRF-TOKEN} (D-45,
 * D-62). Never spring-security-test's {@code csrf()} (#27, {@code TestCodeArchitectureTest}).
 */
public final class WeddingApi {

    public static final String ISSUER = "https://issuer.example/realms/weddingflow";
    public static final String MERGE_PATCH = "application/merge-patch+json";

    private final MockMvc mvc;
    private final JsonMapper json;
    private Cookie csrf;

    public WeddingApi(MockMvc mvc, JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    /** A signed-in person; {@code id} is filled in by {@link #signIn}. */
    public record User(String subject, String email, boolean emailVerified, UUID id) {
    }

    public record Response(int status, JsonNode body, MockHttpServletResponse raw) {

        public String text(String field) {
            return body.get(field).asString();
        }

        public UUID id() {
            return UUID.fromString(text("id"));
        }

        public long version() {
            return body.get("version").asLong();
        }

        /** The Problem's slug (the last path segment of {@code type}). */
        public String problem() {
            String type = body.get("type").asString();
            return type.substring(type.lastIndexOf('/') + 1);
        }

        public String code() {
            return body.has("code") ? body.get("code").asString() : null;
        }

        /** {@code errors[]} as {@code pointer → code}, in order. */
        public Map<String, String> fieldErrors() {
            Map<String, String> errors = new LinkedHashMap<>();
            body.get("errors").forEach(e -> errors.put(e.get("pointer").asString(), e.get("code").asString()));
            return errors;
        }

        /** The Problem body minus the per-request members, to compare two Problems for leaks. */
        public String problemShape() {
            Map<String, Object> shape = new LinkedHashMap<>();
            body.propertyNames().forEach(name -> {
                if (!name.equals("traceId") && !name.equals("instance")) {
                    shape.put(name, body.get(name).toString());
                }
            });
            return shape.toString();
        }
    }

    /** A new user with a unique, verified address; provisioned by a first {@code getMe}. */
    public User signIn(String label) throws Exception {
        return signIn(label, true);
    }

    public User signIn(String label, boolean emailVerified) throws Exception {
        String unique = label + "-" + UUID.randomUUID();
        User user = new User(unique, unique + "@example.test", emailVerified, null);
        Response me = get(user, "/api/v1/users/me");
        assertThat(me.status()).isEqualTo(200);
        return new User(user.subject(), user.email(), emailVerified,
                UUID.fromString(me.body().get("user").get("id").asString()));
    }

    // ---- requests ---------------------------------------------------------------------------

    public Response get(User user, String path) throws Exception {
        return perform(user, MockMvcRequestBuilders.get(path));
    }

    public Response postJson(User user, String path, Object body) throws Exception {
        return perform(user, unsafe(post(path)).contentType(MediaType.APPLICATION_JSON).content(write(body)));
    }

    /** A JSON POST with extra headers (for example {@code Idempotency-Key}). */
    public Response postJson(User user, String path, Object body, Map<String, String> headers) throws Exception {
        MockHttpServletRequestBuilder request = unsafe(post(path)).contentType(MediaType.APPLICATION_JSON)
                .content(write(body));
        headers.forEach(request::header);
        return perform(user, request);
    }

    /** A {@code multipart/form-data} upload with one part {@code file} (the CSV import). */
    public Response upload(User user, String path, byte[] file) throws Exception {
        Cookie cookie = csrf();
        return perform(user, MockMvcRequestBuilders.multipart(path)
                .file(new MockMultipartFile("file", "guests.csv", "text/csv", file))
                .cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue()));
    }

    public Response putJson(User user, String path, Object body) throws Exception {
        return perform(user, unsafe(MockMvcRequestBuilders.put(path)).contentType(MediaType.APPLICATION_JSON)
                .content(write(body)));
    }

    public Response patchJson(User user, String path, Object body) throws Exception {
        return perform(user, unsafe(patch(path)).contentType(MERGE_PATCH).content(write(body)));
    }

    public Response delete(User user, String path) throws Exception {
        return perform(user, unsafe(MockMvcRequestBuilders.delete(path)));
    }

    public Response perform(User user, AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
        if (user != null) {
            request.with(oidcLogin().idToken(t -> t.issuer(ISSUER).subject(user.subject())
                    .claim("email", user.email()).claim("email_verified", user.emailVerified())
                    .claim("name", "Name of " + user.subject().substring(0, user.subject().indexOf('-')))
                    .claim("locale", "en")));
        }
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        String type = response.getContentType();
        boolean isJson = type == null || type.contains("json");   // a CSV download is read from raw()
        return new Response(response.getStatus(), content.isEmpty() || !isJson ? null : json.readTree(content),
                response);
    }

    /** Adds the CSRF cookie and header to an unsafe request. */
    public MockHttpServletRequestBuilder unsafe(MockHttpServletRequestBuilder request) throws Exception {
        Cookie cookie = csrf();
        return request.cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue());
    }

    private Cookie csrf() throws Exception {
        if (csrf == null) {
            Cookie handedOut = mvc.perform(MockMvcRequestBuilders.get("/api/v1/users/me")).andReturn().getResponse()
                    .getCookie("__Host-XSRF-TOKEN");
            assertThat(handedOut).as("CSRF cookie on an anonymous getMe").isNotNull();
            csrf = new Cookie(handedOut.getName(), handedOut.getValue());
        }
        return csrf;
    }

    public String write(Object body) {
        return body instanceof String s ? s : json.writeValueAsString(body);
    }

    // ---- fixtures -----------------------------------------------------------------------------

    /** A valid create body; {@code overrides} replace or add members ({@code null} values kept). */
    public static Map<String, Object> weddingBody(Map<String, Object> overrides) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("displayName", "Dana & Noa");
        body.put("partner1Name", "Dana");
        body.put("partner2Name", "Noa");
        body.put("eventDate", LocalDate.now().plusMonths(6).toString());
        body.put("startTime", "19:30");
        body.put("timeZone", "Asia/Jerusalem");
        body.put("venueName", "Garden");
        body.put("currency", "ILS");
        body.put("locale", "en");
        body.putAll(overrides);
        return body;
    }

    /** A {@code PLANNING} wedding owned by {@code owner}. */
    public Response createWedding(User owner) throws Exception {
        return createWedding(owner, Map.of());
    }

    public Response createWedding(User owner, Map<String, Object> overrides) throws Exception {
        Response created = postJson(owner, "/api/v1/weddings", weddingBody(overrides));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created;
    }

    // ---- direct database access (superuser; verification and set-up only) ----------------------

    /** Adds a member directly (the invite flow is covered by its own tests). */
    public static void addMember(UUID wedding, User user, String role) throws SQLException {
        update("INSERT INTO wedding.wedding_member (wedding_id, user_id, role) VALUES (?, ?, ?)", wedding, user.id(), role);
    }

    /** Moves a wedding to a status as the lifecycle job or a cancellation would, without side effects. */
    public static void forceStatus(UUID wedding, String status) throws SQLException {
        update("""
                UPDATE wedding.wedding
                   SET status = ?,
                       completed_at = CASE WHEN ? IN ('COMPLETED', 'ARCHIVED') THEN now() END,
                       archived_at  = CASE WHEN ? = 'ARCHIVED' THEN now() END,
                       cancelled_at = CASE WHEN ? = 'CANCELLED' THEN now() END,
                       version = version + 1
                 WHERE id = ?
                """, status, status, status, status, wedding);
    }

    public static int update(String sql, Object... params) throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        }
    }

    /** Rows as column → value (text) maps. */
    public static List<Map<String, String>> rows(String sql, Object... params) throws SQLException {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            List<Map<String, String>> rows = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        row.put(rs.getMetaData().getColumnLabel(i), rs.getString(i));
                    }
                    rows.add(row);
                }
            }
            return rows;
        }
    }

    public static long count(String sql, Object... params) throws SQLException {
        return Long.parseLong(rows(sql, params).getFirst().values().iterator().next());
    }

    /** Audit actions of a wedding, oldest first. */
    public static List<String> auditActions(UUID wedding) throws SQLException {
        return rows("SELECT action FROM audit.audit_entry WHERE wedding_id = ? ORDER BY occurred_at, id", wedding)
                .stream().map(r -> r.get("action")).toList();
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }
}
