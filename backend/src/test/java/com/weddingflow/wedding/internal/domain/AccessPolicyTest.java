package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;

/** The decision table of {@code WeddingAccess.require} (API.md §B0, LLD §3.2, D-37, D-47). */
class AccessPolicyTest {

    @ParameterizedTest
    @EnumSource(WeddingStatus.class)
    void aNonMemberGetsNotFoundWhateverTheStatusRoleOrIntent(WeddingStatus status) {
        for (WeddingRole minRole : WeddingRole.values()) {
            for (AccessIntent intent : AccessIntent.values()) {
                assertThat(AccessPolicy.check(Optional.empty(), status, minRole, intent))
                        .hasValueSatisfying(p -> assertThat(p.type()).isEqualTo(ProblemType.NOT_FOUND));
            }
        }
    }

    @Test
    void aRoleBelowTheMinimumIsForbiddenBeforeTheStatusIsLookedAt() {
        // Even on a read-only wedding a too-low role is 403 ROLE, not 409 (role first, API.md §B0).
        Optional<DomainProblem> problem = AccessPolicy.check(Optional.of(WeddingRole.VIEWER), WeddingStatus.ARCHIVED,
                WeddingRole.EDITOR, AccessIntent.WRITE);
        assertThat(problem).hasValueSatisfying(p -> {
            assertThat(p.type()).isEqualTo(ProblemType.FORBIDDEN);
            assertThat(p.extensions()).containsEntry("code", "ROLE").containsEntry("requiredRole", "EDITOR");
        });
        assertThat(AccessPolicy.check(Optional.of(WeddingRole.EDITOR), WeddingStatus.PLANNING, WeddingRole.OWNER,
                AccessIntent.READ)).hasValueSatisfying(p -> assertThat(p.type()).isEqualTo(ProblemType.FORBIDDEN));
    }

    @ParameterizedTest
    @EnumSource(WeddingStatus.class)
    void writeIsRefusedOnReadOnlyWeddingsAndEveryOtherIntentPasses(WeddingStatus status) {
        for (AccessIntent intent : AccessIntent.values()) {
            Optional<DomainProblem> problem = AccessPolicy.check(Optional.of(WeddingRole.OWNER), status,
                    WeddingRole.VIEWER, intent);
            if (intent == AccessIntent.WRITE && status.isReadOnly()) {
                assertThat(problem).hasValueSatisfying(p -> {
                    assertThat(p.type()).isEqualTo(ProblemType.WEDDING_ARCHIVED);
                    assertThat(p.extensions()).containsEntry("weddingStatus", status.name());
                });
            } else {
                assertThat(problem).as("%s on %s", intent, status).isEmpty();
            }
        }
    }

    @Test
    void equalOrHigherRolesPass() {
        for (WeddingRole member : WeddingRole.values()) {
            for (WeddingRole minRole : WeddingRole.values()) {
                assertThat(AccessPolicy.check(Optional.of(member), WeddingStatus.PLANNING, minRole, AccessIntent.WRITE)
                        .isEmpty()).isEqualTo(member.atLeast(minRole));
            }
        }
    }
}
