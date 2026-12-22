package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.swagger.v3.oas.annotations.Operation;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Every {@code /api/v1} mapping is covered by an authorization rule (THREAT_MODEL TM-E1, TM-I1,
 * TM-T2; AT-08). The application has no method-security annotations by design (LLD §3.2: the
 * guard is {@code WeddingAccess.require}, the first statement of every wedding-scoped use case),
 * so this test enumerates the live handler mappings instead of trusting a list, and fails when a
 * new endpoint isn't classified:
 *
 * <ul>
 *   <li><b>public</b>: under {@code /api/v1/public/}, on the stateless guest-token chain, and in
 *       {@link #PUBLIC_OPERATIONS};</li>
 *   <li><b>account</b>: no wedding in the path, scoped to the caller only, and in
 *       {@link #ACCOUNT_OPERATIONS};</li>
 *   <li><b>wedding-scoped</b>: {@code {weddingId}} in the path.</li>
 * </ul>
 *
 * Then, request by request: anonymous → 401 {@code unauthenticated} on every non-public endpoint
 * (no session, valid CSRF, so CSRF isn't what refuses it); a public endpoint without a token → the
 * generic 404 {@code invalid-invitation}; a signed-in <b>non-member</b> on another couple's real
 * wedding → 404 {@code not-found}, the same Problem as for a wedding that doesn't exist (no
 * existence oracle); a <b>{@code VIEWER}</b> on every operation the matrix (THREAT_MODEL §5) marks
 * 403 → 403 {@code forbidden} with {@code code = ROLE} (not CSRF), nothing written.
 */
class EndpointAuthorizationIT extends AbstractPostgresIT {

    /** The guest-token chain (D-22, LLD §9.3); no session involved. */
    static final Set<String> PUBLIC_OPERATIONS = Set.of("getPublicRsvp", "submitPublicRsvp");

    /** No wedding in the path: each acts only on the signed-in caller (THREAT_MODEL §5, "Account"). */
    static final Set<String> ACCOUNT_OPERATIONS = Set.of("getMe", "createWedding", "acceptMemberInvite");
    // getAccountDeletionPreview and deleteAccount (THREAT_MODEL §5) join this list when they are built.

    private static final Pattern PATH_VARIABLE = Pattern.compile("\\{(\\w+)}");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping handlerMapping;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;

    Cookie csrf;

    SampleBodies bodies;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        Cookie handedOut = mvc.perform(MockMvcRequestBuilders.get("/api/v1/users/me")).andReturn().getResponse()
                .getCookie("__Host-XSRF-TOKEN");
        assertThat(handedOut).isNotNull();
        csrf = new Cookie(handedOut.getName(), handedOut.getValue());
        bodies = new SampleBodies(json.readTree(mvc.perform(MockMvcRequestBuilders.get("/v3/api-docs"))
                .andReturn().getResponse().getContentAsString()));
    }

    @Test
    void every_api_mapping_is_public_account_level_or_wedding_scoped() {
        List<Endpoint> endpoints = endpoints();
        assertThat(endpoints).hasSizeGreaterThan(50);
        List<String> unclassified = new ArrayList<>();
        Set<String> seenPublic = new TreeSet<>();
        Set<String> seenAccount = new TreeSet<>();
        for (Endpoint endpoint : endpoints) {
            if (endpoint.path().startsWith("/api/v1/public/")) {
                if (PUBLIC_OPERATIONS.contains(endpoint.operationId())) {
                    seenPublic.add(endpoint.operationId());
                } else {
                    unclassified.add(endpoint + " (under /public/ but not on the public allow-list)");
                }
            } else if (endpoint.weddingScoped()) {
                if (ACCOUNT_OPERATIONS.contains(endpoint.operationId())
                        || PUBLIC_OPERATIONS.contains(endpoint.operationId())) {
                    unclassified.add(endpoint + " (wedding-scoped but on an allow-list)");
                }
            } else if (ACCOUNT_OPERATIONS.contains(endpoint.operationId())) {
                seenAccount.add(endpoint.operationId());
            } else {
                unclassified.add(endpoint + " (no {weddingId} and not on the account allow-list)");
            }
        }
        assertThat(unclassified).as("unclassified /api/v1 mappings").isEmpty();
        assertThat(seenPublic).as("stale public allow-list entries").isEqualTo(new TreeSet<>(PUBLIC_OPERATIONS));
        assertThat(seenAccount).as("stale account allow-list entries").isEqualTo(new TreeSet<>(ACCOUNT_OPERATIONS));
    }

    @Test
    void anonymous_callers_get_401_on_every_non_public_endpoint_and_the_generic_404_on_public_ones()
            throws Exception {
        List<String> failures = new ArrayList<>();
        for (Endpoint endpoint : endpoints()) {
            Response response = api.perform(null, request(endpoint, UUID.randomUUID()));
            String expected = endpoint.path().startsWith("/api/v1/public/") ? "404 invalid-invitation"
                    : "401 unauthenticated";
            String actual = response.status() + " " + slug(response);
            if (!expected.equals(actual)) {
                failures.add(endpoint + " → " + actual);
            }
        }
        assertThat(failures).as("anonymous requests not refused").isEmpty();
    }

    @Test
    void a_non_member_gets_the_same_404_on_another_couples_wedding_as_on_a_missing_one() throws Exception {
        User owner = api.signIn("cov-owner");
        UUID wedding = api.createWedding(owner).id();
        User stranger = api.signIn("cov-stranger");
        long auditRows = WeddingApi.count("SELECT count(*) FROM audit.audit_entry WHERE wedding_id = ?", wedding);

        List<String> failures = new ArrayList<>();
        for (Endpoint endpoint : endpoints()) {
            if (!endpoint.weddingScoped()) {
                continue;
            }
            Response real = api.perform(stranger, request(endpoint, wedding));
            Response missing = api.perform(stranger, request(endpoint, UUID.randomUUID()));
            if (real.status() != 404 || !"not-found".equals(slug(real))) {
                failures.add(endpoint + " → " + real.status() + " " + slug(real));
            } else if (!real.problemShape().equals(missing.problemShape())) {
                failures.add(endpoint + " → differs from a missing wedding: " + real.problemShape() + " vs "
                        + missing.problemShape());
            }
        }
        assertThat(failures).as("wedding-scoped endpoints reachable by a non-member").isEmpty();
        assertThat(WeddingApi.count("SELECT count(*) FROM audit.audit_entry WHERE wedding_id = ?", wedding))
                .as("a non-member changed nothing").isEqualTo(auditRows);
    }

    @Test
    void a_viewer_gets_403_on_every_operation_the_matrix_denies_to_viewers() throws Exception {
        User owner = api.signIn("cov-owner");
        UUID wedding = api.createWedding(owner).id();
        User viewer = api.signIn("cov-viewer");
        WeddingApi.addMember(wedding, viewer, "VIEWER");
        Set<String> deniedToViewers = AuthorizationMatrix.operationsWhere("VIEWER", "403");
        assertThat(deniedToViewers).contains("createGuest", "deleteWedding", "createSeatingSuggestion");
        long auditRows = WeddingApi.count("SELECT count(*) FROM audit.audit_entry WHERE wedding_id = ?", wedding);

        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (Endpoint endpoint : endpoints()) {
            if (!deniedToViewers.contains(endpoint.operationId())) {
                continue;
            }
            checked++;
            Response response = api.perform(viewer, request(endpoint, wedding));
            if (response.status() != 403 || !"forbidden".equals(slug(response)) || !"ROLE".equals(response.code())) {
                failures.add(endpoint + " → " + response.status() + " " + slug(response) + " " + response.code());
            }
        }
        assertThat(checked).as("operations checked").isEqualTo(deniedToViewers.size());
        assertThat(failures).as("operations a VIEWER may not call").isEmpty();
        assertThat(WeddingApi.count("SELECT count(*) FROM audit.audit_entry WHERE wedding_id = ?", wedding))
                .as("a viewer changed nothing").isEqualTo(auditRows);
    }

    // ---- helpers ----------------------------------------------------------------------------

    record Endpoint(HttpMethod method, String path, String operationId, boolean multipart, boolean mergePatch) {

        boolean weddingScoped() {
            return path.contains("{weddingId}");
        }

        boolean unsafe() {
            return method != HttpMethod.GET && method != HttpMethod.HEAD && method != HttpMethod.OPTIONS;
        }

        @Override
        public String toString() {
            return operationId + " " + method + " " + path;
        }
    }

    /** The live {@code /api/v1} handler mappings, one entry per method and path. */
    List<Endpoint> endpoints() {
        List<Endpoint> endpoints = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = entry.getKey();
            Operation operation = entry.getValue().getMethodAnnotation(Operation.class);
            Set<MediaType> consumes = info.getConsumesCondition().getConsumableMediaTypes();
            boolean multipart = consumes.contains(MediaType.MULTIPART_FORM_DATA);
            boolean mergePatch = consumes.stream().anyMatch(t -> t.getSubtype().equals("merge-patch+json"));
            for (String path : info.getPatternValues()) {
                if (!path.startsWith("/api/v1/")) {
                    continue;
                }
                assertThat(operation).as("@Operation on " + entry.getValue()).isNotNull();
                for (var method : info.getMethodsCondition().getMethods()) {
                    endpoints.add(new Endpoint(HttpMethod.valueOf(method.name()), path, operation.operationId(),
                            multipart, mergePatch));
                }
            }
        }
        return endpoints;
    }

    /**
     * A request a member could plausibly send: {@code weddingId} as given, every other path id a
     * random UUID, CSRF and an {@code Idempotency-Key} on unsafe methods, and a well-formed body
     * ({@link SampleBodies}, or an empty CSV), so that the shape checks pass and authorization is
     * what answers.
     */
    AbstractMockHttpServletRequestBuilder<?> request(Endpoint endpoint, UUID wedding) throws Exception {
        StringBuilder uri = new StringBuilder();
        Matcher matcher = PATH_VARIABLE.matcher(endpoint.path());
        while (matcher.find()) {
            String value = matcher.group(1).equals("weddingId") ? wedding.toString() : UUID.randomUUID().toString();
            matcher.appendReplacement(uri, value);
        }
        matcher.appendTail(uri);
        if (!endpoint.unsafe()) {
            return MockMvcRequestBuilders.request(endpoint.method(), uri.toString());
        }
        AbstractMockHttpServletRequestBuilder<?> request;
        if (endpoint.multipart()) {
            request = MockMvcRequestBuilders.multipart(endpoint.method(), uri.toString())
                    .file(new MockMultipartFile("file", "guests.csv", "text/csv", new byte[0]));
        } else {
            request = MockMvcRequestBuilders.request(endpoint.method(), uri.toString());
            Object body = bodies.of(endpoint.operationId());
            if (body != null) {
                request.contentType(endpoint.mergePatch() ? WeddingApi.MERGE_PATCH : MediaType.APPLICATION_JSON_VALUE)
                        .content(json.writeValueAsString(body));
            }
        }
        return request.cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                .header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private static String slug(Response response) {
        return response.body() != null && response.body().has("type") ? response.problem() : "(no problem)";
    }
}
