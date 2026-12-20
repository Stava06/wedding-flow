package com.weddingflow.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.weddingflow.audit.internal.app.AuditRetention;
import com.weddingflow.platform.web.TraceIds;
import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.RuntimeRoleGuard;
import com.weddingflow.support.TestBeans;

/**
 * The audit module bootstrapped alone (LLD §11.3, {@code @ApplicationModuleTest} STANDALONE:
 * audit plus the shared modules), exercised through its public API. Rows are read back as the
 * superuser, because the runtime role has INSERT only (T12).
 */
@ApplicationModuleTest
@ActiveProfiles("test")
@Import({RuntimeRoleGuard.class, TestBeans.class})
class AuditModuleIT {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        AbstractPostgresIT.register(registry);
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    AuditLog auditLog;

    @Autowired
    AuditRetention retention;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    TenantContext tenant;

    @AfterEach
    void clearMdc() {
        MDC.remove(TraceIds.MDC_KEY);
    }

    @Test
    void bootsWithoutAnyBusinessModule() {
        assertThat(context.getBeanNamesForType(AuditLog.class)).hasSize(1);
        assertThat(Arrays.stream(context.getBeanDefinitionNames())
                .map(context::getType)
                .filter(type -> type != null && type.getPackageName().startsWith("com.weddingflow."))
                .map(Class::getPackageName)
                .filter(name -> !name.startsWith("com.weddingflow.audit") && !name.startsWith("com.weddingflow.platform")
                        && !name.startsWith("com.weddingflow.shared") && !name.startsWith("com.weddingflow.support")))
                .isEmpty();
    }

    @Test
    void recordsAUserActionWithTargetDetailsAndTheTraceId() throws SQLException {
        UUID wedding = UUID.randomUUID();
        UUID user = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID household = UUID.randomUUID();
        String trace = "0123456789abcdef0123456789abcdef";
        MDC.put(TraceIds.MDC_KEY, trace);

        Map<String, Integer> counts = new LinkedHashMap<>();
        counts.put("removed", 1);
        counts.put("guests", 3);
        asWedding(wedding, () -> tx.executeWithoutResult(status -> auditLog.record(new AuditEntry(
                Optional.of(WeddingId.of(wedding)), new Actor.User(UserId.of(user)), AuditAction.MEMBER_REMOVED,
                Optional.of(new TargetRef("WEDDING_MEMBER", member)),
                new AuditDetails(Map.of("householdId", household), counts)))));

        Map<String, String> row = rowWhere("wedding_id", wedding);
        assertThat(row).containsEntry("actor_kind", "USER")
                .containsEntry("actor_user_id", user.toString())
                .containsEntry("action", "MEMBER_REMOVED")
                .containsEntry("target_type", "WEDDING_MEMBER")
                .containsEntry("target_id", member.toString())
                .containsEntry("correlation_id", trace)
                // jsonb normalizes key order; the app writes keys sorted anyway
                .containsEntry("details", "{\"ids\": {\"householdId\": \"" + household + "\"}, "
                        + "\"counts\": {\"guests\": 3, \"removed\": 1}}");
        assertThat(UUID.fromString(row.get("id")).version()).isEqualTo(7);
    }

    @Test
    void recordsAccountDeletionWithoutWeddingOrDetails() throws SQLException {
        UUID user = UUID.randomUUID();
        tx.executeWithoutResult(status -> auditLog.record(new AuditEntry(Optional.empty(),
                new Actor.User(UserId.of(user)), AuditAction.ACCOUNT_DELETED, Optional.empty(), AuditDetails.none())));

        Map<String, String> row = rowWhere("actor_user_id", user);
        assertThat(row).containsEntry("wedding_id", null)
                .containsEntry("action", "ACCOUNT_DELETED")
                .containsEntry("target_type", null)
                .containsEntry("target_id", null)
                .containsEntry("details", null)
                .containsEntry("correlation_id", null);
    }

    @Test
    void guestLinkAndSystemActorsKeepTheirReferenceInDetails() throws SQLException {
        UUID wedding = UUID.randomUUID();
        UUID invitation = UUID.randomUUID();
        UUID otherWedding = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            asWedding(wedding, () -> auditLog.record(new AuditEntry(Optional.of(WeddingId.of(wedding)),
                    new Actor.GuestLink(new InvitationId(invitation)), AuditAction.LINK_REVEALED,
                    Optional.empty(), AuditDetails.none())));
            asWedding(otherWedding, () -> auditLog.record(new AuditEntry(Optional.of(WeddingId.of(otherWedding)),
                    new Actor.System("wedding-retention"), AuditAction.WEDDING_DELETED,
                    Optional.empty(), AuditDetails.none())));
        });

        assertThat(rowWhere("wedding_id", wedding))
                .containsEntry("actor_kind", "GUEST_LINK")
                .containsEntry("actor_user_id", null)
                .containsEntry("details", "{\"actor\": {\"invitationId\": \"" + invitation + "\"}}");
        assertThat(rowWhere("wedding_id", otherWedding))
                .containsEntry("actor_kind", "SYSTEM")
                .containsEntry("details", "{\"actor\": {\"job\": \"wedding-retention\"}}");
    }

    /** HLD §4.2: the entry is part of the caller's transaction, so it rolls back with it. */
    @Test
    void entryRollsBackWithTheCallersTransaction() throws SQLException {
        UUID wedding = UUID.randomUUID();
        asWedding(wedding, () -> tx.executeWithoutResult(status -> {
            auditLog.record(new AuditEntry(Optional.of(WeddingId.of(wedding)), new Actor.User(UserId.of(UUID.randomUUID())),
                    AuditAction.WEDDING_CANCELLED, Optional.empty(), AuditDetails.none()));
            status.setRollbackOnly();
        }));

        assertThat(count("wedding_id", wedding)).isZero();
    }

    /** LLD §7.1: MANDATORY, so a call outside a transaction fails instead of autocommitting. */
    @Test
    void recordingWithoutATransactionFails() throws SQLException {
        UUID wedding = UUID.randomUUID();
        assertThatThrownBy(() -> auditLog.record(new AuditEntry(Optional.of(WeddingId.of(wedding)),
                new Actor.System("test"), AuditAction.WEDDING_DELETED, Optional.empty(), AuditDetails.none())))
                .isInstanceOf(IllegalTransactionStateException.class);

        assertThat(count("wedding_id", wedding)).isZero();
    }

    @Test
    void malformedTraceIdIsNotStored() throws SQLException {
        UUID wedding = UUID.randomUUID();
        MDC.put(TraceIds.MDC_KEY, "not a trace id: alice@example.test");
        asWedding(wedding, () -> tx.executeWithoutResult(status -> auditLog.record(new AuditEntry(
                Optional.of(WeddingId.of(wedding)), new Actor.System("test"), AuditAction.WEDDING_DELETED,
                Optional.empty(), AuditDetails.none()))));

        assertThat(rowWhere("wedding_id", wedding)).containsEntry("correlation_id", null);
    }

    @Test
    void retentionPurgesThroughTheDefinerFunction() throws SQLException {
        UUID wedding = UUID.randomUUID();
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement("""
                     INSERT INTO audit.audit_entry (wedding_id, actor_kind, action, occurred_at)
                     VALUES (?, 'SYSTEM', 'WEDDING_DELETED', now() - interval '25 months'),
                            (?, 'SYSTEM', 'WEDDING_CANCELLED', now() - interval '23 months')
                     """)) {
            ps.setObject(1, wedding);
            ps.setObject(2, wedding);
            ps.executeUpdate();
        }

        assertThat(retention.purgeExpired()).isGreaterThanOrEqualTo(1);

        assertThat(rowWhere("wedding_id", wedding)).containsEntry("action", "WEDDING_CANCELLED");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private static Map<String, String> rowWhere(String column, UUID value) throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement("""
                     SELECT id, wedding_id, actor_kind, actor_user_id, action, target_type, target_id,
                            details, correlation_id
                       FROM audit.audit_entry WHERE %s = ?
                     """.formatted(column))) {
            ps.setObject(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).as("row with %s = %s", column, value).isTrue();
                Map<String, String> row = new LinkedHashMap<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                    row.put(rs.getMetaData().getColumnName(i), rs.getString(i));
                }
                assertThat(rs.next()).as("exactly one row with %s = %s", column, value).isFalse();
                return row;
            }
        }
    }

    private static int count(String column, UUID value) throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser();
             PreparedStatement ps = su.prepareStatement(
                     "SELECT count(*) FROM audit.audit_entry WHERE %s = ?".formatted(column))) {
            ps.setObject(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** V11: an entry for a wedding is written under that wedding's context (the audit_append policy). */
    private void asWedding(UUID wedding, Runnable work) {
        tenant.callAs(WeddingId.of(wedding), () -> {
            work.run();
            return null;
        });
    }
}
