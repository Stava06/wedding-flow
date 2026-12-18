package com.weddingflow.wedding.internal.web;

import static com.weddingflow.wedding.internal.web.WeddingApi.addMember;
import static com.weddingflow.wedding.internal.web.WeddingApi.count;
import static com.weddingflow.wedding.internal.web.WeddingApi.rows;
import static com.weddingflow.wedding.internal.web.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.wedding.MembershipChanged;
import com.weddingflow.wedding.WeddingDeleted;
import com.weddingflow.wedding.WeddingRetentionDue;
import com.weddingflow.wedding.WeddingStatusChanged;
import com.weddingflow.wedding.internal.web.WeddingApi.User;

/**
 * The wedding jobs (LLD §4.5, §5.1; WED-3/4, PRV-2, D-23) through the real {@code WeddingJobs}
 * bean (its crons are off in tests, so the test calls them), and the module's events (LLD §4).
 * The database is shared, so the jobs also process other tests' due weddings; every assertion
 * is about this test's own weddings.
 */
@RecordApplicationEvents
class WeddingJobsIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ApplicationContext context;

    @Autowired
    ApplicationEvents events;

    WeddingApi api;
    User owner;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        wedding = api.createWedding(owner).id();
        path = "/api/v1/weddings/" + wedding;
    }

    @Test
    void lifecycleCompletesThenArchivesOnceAndArchivingRevokesInvites() throws Exception {
        UUID invite = api.postJson(owner, path + "/member-invites",
                Map.of("email", "partner@example.test", "role", "OWNER")).id();
        setEventDate(LocalDate.now().minusDays(2));

        runJob("runLifecycle");
        assertThat(status()).isEqualTo("COMPLETED");
        assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE id = ? AND revoked_at IS NULL", invite))
                .as("completing doesn't touch invites").isEqualTo(1);
        assertThat(statusEvents()).containsExactly(transition(WeddingStatus.PLANNING, WeddingStatus.COMPLETED));

        setEventDate(LocalDate.now().minusDays(31));
        runJob("runLifecycle");
        runJob("runLifecycle");   // a repeat matches nothing (HLD §10)
        assertThat(status()).isEqualTo("ARCHIVED");
        assertThat(rows("SELECT completed_at IS NOT NULL AND archived_at IS NOT NULL AS stamped FROM wedding.wedding "
                + "WHERE id = ?", wedding).getFirst()).containsEntry("stamped", "t");
        assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE id = ? AND revoked_at IS NULL", invite))
                .isZero();
        Map<String, String> email = rows("SELECT status, attempts FROM notification.email_message WHERE content_ref = ?",
                invite).getFirst();
        // Cancelled, or claimed by a background worker first (then its renderer cancels it).
        assertThat(email.get("status").equals("CANCELLED") || Integer.parseInt(email.get("attempts")) > 0)
                .as(email.toString()).isTrue();
        assertThat(statusEvents()).containsExactly(transition(WeddingStatus.PLANNING, WeddingStatus.COMPLETED),
                transition(WeddingStatus.COMPLETED, WeddingStatus.ARCHIVED));
    }

    @Test
    void retentionIsPublishedOncePerWeddingWithItsAnchorDate() throws Exception {
        LocalDate eventDate = LocalDate.now().minusDays(400);
        WeddingApi.forceStatus(wedding, "COMPLETED");
        setEventDate(eventDate);

        runJob("runRetention");
        runJob("runRetention");
        assertThat(events.stream(WeddingRetentionDue.class).filter(e -> e.weddingId().value().equals(wedding)))
                .singleElement().satisfies(e -> assertThat(e.anchorDate()).isEqualTo(eventDate));
        assertThat(rows("SELECT retention_published_at IS NOT NULL AS done FROM wedding.wedding WHERE id = ?", wedding)
                .getFirst()).containsEntry("done", "t");
    }

    @Test
    void thePurgeDeletesInvitesClosedLongAgo() throws Exception {
        UUID invite = api.postJson(owner, path + "/member-invites",
                Map.of("email", "old@example.test", "role", "EDITOR")).id();
        api.delete(owner, path + "/member-invites/" + invite);
        update("""
                UPDATE wedding.member_invite
                   SET created_at = now() - interval '40 days', expires_at = now() - interval '33 days',
                       revoked_at = now() - interval '31 days'
                 WHERE id = ?""", invite);
        runJob("purgeInvites");
        assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE id = ?", invite)).isZero();
    }

    @Test
    void membershipAndDeletionEventsCarryIdsOnly() throws Exception {
        User editor = api.signIn("editor");
        addMember(wedding, editor, "EDITOR");
        api.patchJson(owner, path + "/members/" + editor.id(), Map.of("role", "OWNER", "version", 0));
        api.delete(editor, path + "/members/" + editor.id());

        assertThat(events.stream(MembershipChanged.class).filter(e -> e.weddingId().value().equals(wedding)))
                .extracting(MembershipChanged::userId, MembershipChanged::role, MembershipChanged::change)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(UserId.of(editor.id()), Optional.of(WeddingRole.OWNER),
                                MembershipChanged.Change.ROLE_CHANGED),
                        org.assertj.core.groups.Tuple.tuple(UserId.of(editor.id()), Optional.empty(),
                                MembershipChanged.Change.REMOVED));

        api.postJson(owner, path + "/deletion", Map.of("confirmName", "Dana & Noa"));
        assertThat(events.stream(WeddingDeleted.class).filter(e -> e.weddingId().value().equals(wedding)))
                .singleElement().satisfies(e -> assertThat(e.deletedBy()).contains(UserId.of(owner.id())));
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private void runJob(String method) throws ClassNotFoundException {
        Object jobs = context.getBean(Class.forName("com.weddingflow.wedding.internal.jobs.WeddingJobs"));
        ReflectionTestUtils.invokeMethod(jobs, method);
    }

    private void setEventDate(LocalDate date) throws Exception {
        update("UPDATE wedding.wedding SET event_date = ?, rsvp_deadline = NULL WHERE id = ?", date, wedding);
    }

    private String status() throws Exception {
        return rows("SELECT status FROM wedding.wedding WHERE id = ?", wedding).getFirst().get("status");
    }

    private java.util.List<String> statusEvents() {
        return events.stream(WeddingStatusChanged.class).filter(e -> e.weddingId().equals(WeddingId.of(wedding)))
                .map(e -> e.from() + "->" + e.to()).toList();
    }

    private static String transition(WeddingStatus from, WeddingStatus to) {
        return from + "->" + to;
    }
}
