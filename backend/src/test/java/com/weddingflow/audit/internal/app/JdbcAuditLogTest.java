package com.weddingflow.audit.internal.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.UserId;

/** The hand-written details JSON is canonical: sorted keys, empty members omitted. */
class JdbcAuditLogTest {

    private static final UUID A = UUID.fromString("0193a0a0-0000-7000-8000-000000000001");
    private static final UUID B = UUID.fromString("0193a0a0-0000-7000-8000-000000000002");

    @Test
    void userActorWithNoDetailsHasNoJson() {
        assertThat(JdbcAuditLog.detailsJson(new Actor.User(UserId.of(A)), AuditDetails.none())).isNull();
    }

    @Test
    void membersAndKeysAreSorted() {
        String json = JdbcAuditLog.detailsJson(new Actor.GuestLink(new InvitationId(A)),
                new AuditDetails(Map.of("toHouseholdId", B, "fromHouseholdId", A), Map.of("moved", 2, "guests", 7)));

        assertThat(json).isEqualTo("{\"actor\":{\"invitationId\":\"" + A + "\"},"
                + "\"counts\":{\"guests\":7,\"moved\":2},"
                + "\"ids\":{\"fromHouseholdId\":\"" + A + "\",\"toHouseholdId\":\"" + B + "\"}}");
    }

    @Test
    void systemActorKeepsItsJobName() {
        assertThat(JdbcAuditLog.detailsJson(new Actor.System("audit-purge"), AuditDetails.none()))
                .isEqualTo("{\"actor\":{\"job\":\"audit-purge\"}}");
        assertThat(JdbcAuditLog.actorKind(new Actor.System("audit-purge"))).isEqualTo("SYSTEM");
    }
}
