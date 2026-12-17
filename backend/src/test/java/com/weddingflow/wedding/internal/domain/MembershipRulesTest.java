package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;

/** CONCURRENCY §12 as amended by D-47. */
class MembershipRulesTest {

    private static final UUID WEDDING = UUID.randomUUID();

    @Test
    void demotingTheLastOwnerIsRefusedAndNamesTheWedding() {
        assertThat(MembershipRules.checkRoleChange(WeddingRole.OWNER, WeddingRole.EDITOR, 1, WEDDING, "Dana & Noa"))
                .hasValueSatisfying(p -> {
                    assertThat(p.type()).isEqualTo(ProblemType.LAST_OWNER);
                    assertThat(p.extensions()).containsEntry("weddingId", WEDDING.toString())
                            .containsEntry("weddingName", "Dana & Noa");
                });
    }

    @Test
    void roleChangesThatKeepAnOwnerPass() {
        assertThat(MembershipRules.checkRoleChange(WeddingRole.OWNER, WeddingRole.VIEWER, 2, WEDDING, "w")).isEmpty();
        assertThat(MembershipRules.checkRoleChange(WeddingRole.OWNER, WeddingRole.OWNER, 1, WEDDING, "w")).isEmpty();
        assertThat(MembershipRules.checkRoleChange(WeddingRole.EDITOR, WeddingRole.VIEWER, 1, WEDDING, "w")).isEmpty();
        assertThat(MembershipRules.checkRoleChange(WeddingRole.VIEWER, WeddingRole.OWNER, 1, WEDDING, "w")).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(WeddingStatus.class)
    void theLastOwnerMayLeaveOnlyAReadOnlyWedding(WeddingStatus status) {
        assertThat(MembershipRules.checkRemoval(WeddingRole.OWNER, 1, status, WEDDING, "w").isPresent())
                .isEqualTo(!status.isReadOnly());
        assertThat(MembershipRules.checkRemoval(WeddingRole.OWNER, 2, status, WEDDING, "w")).isEmpty();
        assertThat(MembershipRules.checkRemoval(WeddingRole.EDITOR, 1, status, WEDDING, "w")).isEmpty();
        assertThat(MembershipRules.checkRemoval(WeddingRole.VIEWER, 0, status, WEDDING, "w")).isEmpty();
    }

    @Test
    void higherKeepsTheMorePrivilegedRole() {
        assertThat(MembershipRules.higher(WeddingRole.OWNER, WeddingRole.EDITOR)).isEqualTo(WeddingRole.OWNER);
        assertThat(MembershipRules.higher(WeddingRole.VIEWER, WeddingRole.EDITOR)).isEqualTo(WeddingRole.EDITOR);
        assertThat(MembershipRules.higher(WeddingRole.EDITOR, WeddingRole.EDITOR)).isEqualTo(WeddingRole.EDITOR);
    }
}
