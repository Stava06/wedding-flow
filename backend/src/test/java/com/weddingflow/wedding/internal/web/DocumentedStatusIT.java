package com.weddingflow.wedding.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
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
 * The contract's success statuses are the real ones (API.md §B): every operation in the generated
 * document is called once on its happy path, and the status it returns must be the only 2xx the
 * document lists for it; a documented 201 must also come with a {@code Location} header. springdoc
 * derives the status from annotations, not from what a {@code ResponseEntity} returns, so without
 * this a create could be documented as 200 while answering 201. A new operation fails the test
 * until it is added here.
 */
class DocumentedStatusIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    List<EmailContentProvider> providers;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void everyOperationReturnsItsDocumentedSuccessStatus() throws Exception {
        WeddingApi api = new WeddingApi(mvc, json);
        User owner = api.signIn("owner");
        User bob = api.signIn("bob");
        User partner = api.signIn("partner");
        Map<String, Response> actual = new LinkedHashMap<>();

        actual.put("getMe", api.get(owner, "/api/v1/users/me"));
        Response wedding = api.createWedding(owner);
        actual.put("createWedding", wedding);
        UUID id = wedding.id();
        String path = "/api/v1/weddings/" + id;
        actual.put("getWedding", api.get(owner, path));
        actual.put("updateWedding", api.patchJson(owner, path, Map.of("displayName", "Renamed", "version", 0)));

        addMember(id, bob, "EDITOR");
        actual.put("listMembers", api.get(owner, path + "/members"));
        actual.put("updateMemberRole", api.patchJson(owner, path + "/members/" + bob.id(),
                Map.of("role", "VIEWER", "version", 0)));
        actual.put("removeMember", api.delete(owner, path + "/members/" + bob.id()));

        Response option = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish"));
        actual.put("createMealOption", option);
        actual.put("listMealOptions", api.get(owner, path + "/meal-options"));
        actual.put("updateMealOption", api.patchJson(owner, path + "/meal-options/" + option.id(),
                Map.of("name", "Salmon", "version", 0)));
        actual.put("retireMealOption", api.delete(owner, path + "/meal-options/" + option.id()));

        Response invite = api.postJson(owner, path + "/member-invites",
                Map.of("email", partner.email(), "role", "EDITOR"));
        actual.put("createMemberInvite", invite);
        actual.put("listMemberInvites", api.get(owner, path + "/member-invites"));
        actual.put("acceptMemberInvite", api.postJson(partner, "/api/v1/member-invites/acceptance",
                Map.of("token", token(id, invite.id()))));
        Response another = api.postJson(owner, path + "/member-invites",
                Map.of("email", "later@example.test", "role", "EDITOR"));
        actual.put("revokeMemberInvite", api.delete(owner, path + "/member-invites/" + another.id()));

        actual.put("cancelWedding", api.postJson(owner, path + "/cancellation",
                Map.of("version", api.get(owner, path).version())));
        actual.put("deleteWedding", api.postJson(owner, path + "/deletion", Map.of("confirmName", "Renamed")));

        Map<String, Documented> documented = documented(api, owner);
        assertThat(actual.keySet()).as("operations exercised here vs the contract")
                .containsExactlyInAnyOrderElementsOf(documented.keySet());
        documented.forEach((operationId, doc) -> {
            Response response = actual.get(operationId);
            assertThat(doc.successStatuses()).as(operationId + ": documented 2xx")
                    .containsExactly(String.valueOf(response.status()));
            if (doc.successStatuses().contains("201")) {
                assertThat(doc.createdHasLocation()).as(operationId + ": documented Location header").isTrue();
                assertThat(response.raw().getHeader("Location")).as(operationId + ": Location header")
                        .isNotBlank();
            }
        });
    }

    record Documented(Set<String> successStatuses, boolean createdHasLocation) {
    }

    private Map<String, Documented> documented(WeddingApi api, User user) throws Exception {
        JsonNode spec = api.get(user, "/v3/api-docs").body();
        Map<String, Documented> operations = new TreeMap<>();
        for (JsonNode pathItem : spec.get("paths")) {
            for (JsonNode operation : pathItem) {
                if (!operation.has("operationId")) {
                    continue;
                }
                Set<String> success = new TreeSet<>();
                operation.get("responses").propertyNames().forEach(code -> {
                    if (code.startsWith("2")) {
                        success.add(code);
                    }
                });
                JsonNode created = operation.get("responses").get("201");
                operations.put(operation.get("operationId").asString(), new Documented(success,
                        created != null && created.has("headers") && created.get("headers").has("Location")));
            }
        }
        assertThat(operations).isNotEmpty();
        return operations;
    }

    /** The invite's token, from the email it would send (as {@code MemberInviteEndpointIT} does). */
    private String token(UUID wedding, UUID invite) {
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
