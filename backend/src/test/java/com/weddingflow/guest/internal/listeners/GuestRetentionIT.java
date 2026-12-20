package com.weddingflow.guest.internal.listeners;

import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.User;

/**
 * PRV-2 retention (D-11, D-23; LLD §6.9, DATABASE_DESIGN §6): the durable
 * {@code WeddingRetentionDue} anonymizes every guest and household ({@code guest}) and destroys
 * the invitation tokens ({@code invitation}), and the publication is completed.
 */
class GuestRetentionIT extends AbstractPostgresIT {

    /** The wedding's retention publications that a listener hasn't completed yet. */
    private static final String PENDING_RETENTION = """
            SELECT count(*) FROM platform.event_publication
             WHERE event_type LIKE '%WeddingRetentionDue' AND serialized_event LIKE ? AND completion_date IS NULL""";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ApplicationContext context;

    @Test
    void retentionAnonymizesGuestsHouseholdsAndInvitationTokens() throws Exception {
        WeddingApi api = new WeddingApi(mvc, json);
        User owner = api.signIn("owner");
        UUID wedding = api.createWedding(owner).id();
        String path = "/api/v1/weddings/" + wedding;
        UUID household = api.postJson(owner, path + "/households", Map.of("displayName", "Levis",
                "contactEmail", "levis@example.test", "guests", java.util.List.of(
                        Map.of("firstName", "Dana", "lastName", "Levi", "phone", "+972501234567")))).id();
        WeddingApi.forceStatus(wedding, "COMPLETED");
        update("UPDATE wedding.wedding SET event_date = ?, rsvp_deadline = NULL WHERE id = ?",
                LocalDate.now().minusDays(400), wedding);

        Object jobs = context.getBean(Class.forName("com.weddingflow.wedding.internal.jobs.WeddingJobs"));
        ReflectionTestUtils.invokeMethod(jobs, "runRetention");

        // Wait for every durable listener (guest and invitation run in parallel), not only one of them.
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (count(PENDING_RETENTION, "%" + wedding + "%") > 0 && Instant.now().isBefore(deadline)) {
            Thread.sleep(50);
        }
        assertThat(count("""
                SELECT count(*) FROM platform.event_publication
                 WHERE event_type LIKE '%WeddingRetentionDue' AND serialized_event LIKE ?""", "%" + wedding + "%"))
                .as("guest and invitation retention publications").isGreaterThanOrEqualTo(2);
        assertThat(rows("SELECT first_name, last_name, phone, name_key, anonymized_at IS NOT NULL AS done "
                + "FROM guest.guest WHERE wedding_id = ?", wedding)).singleElement().satisfies(g -> assertThat(g)
                .containsEntry("first_name", "Guest").containsEntry("last_name", null).containsEntry("phone", null)
                .containsEntry("name_key", "guest").containsEntry("done", "t"));
        assertThat(rows("SELECT display_name, contact_email, anonymized_at IS NOT NULL AS done "
                + "FROM guest.household WHERE id = ?", household)).singleElement().satisfies(h -> assertThat(h)
                .containsEntry("contact_email", null).containsEntry("done", "t")
                .doesNotContainEntry("display_name", "Levis"));
        assertThat(rows("SELECT token_hash IS NULL AND token_ciphertext IS NULL AND token_kid IS NULL AS gone, "
                + "anonymized_at IS NOT NULL AS done FROM invitation.invitation WHERE wedding_id = ?", wedding))
                .singleElement().satisfies(i -> assertThat(i).containsEntry("gone", "t").containsEntry("done", "t"));
        assertThat(count(PENDING_RETENTION, "%" + wedding + "%")).as("every listener completed").isZero();
    }
}
