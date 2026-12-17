package com.weddingflow.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.weddingflow.shared.UserId;

/** The typed audit records accept ids, counts and identifiers only: no room for PII (TM-I10). */
class AuditEntryTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "Guest", "alice@example.test", "first name", "id-1", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void detailKeysMustBeCamelCaseIdentifiers(String key) {
        assertThatIllegalArgumentException().isThrownBy(() -> new AuditDetails(Map.of(key, UUID.randomUUID()), Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new AuditDetails(Map.of(), Map.of(key, 1)));
    }

    @Test
    void detailsRejectNullsAndNegativeCounts() {
        Map<String, UUID> nullKey = new HashMap<>();
        nullKey.put(null, UUID.randomUUID());
        Map<String, UUID> nullValue = new HashMap<>();
        nullValue.put("guestId", null);

        assertThatIllegalArgumentException().isThrownBy(() -> new AuditDetails(nullKey, Map.of()));
        assertThatNullPointerException().isThrownBy(() -> new AuditDetails(nullValue, Map.of()));
        assertThatNullPointerException().isThrownBy(() -> new AuditDetails(null, Map.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> new AuditDetails(Map.of(), Map.of("guests", -1)));
    }

    @Test
    void detailsAreCopiedSortedAndImmutable() {
        Map<String, Integer> counts = new HashMap<>(Map.of("moved", 2, "guests", 5));
        AuditDetails details = new AuditDetails(Map.of(), counts);
        counts.put("added", 1);

        assertThat(details.counts()).containsExactly(Map.entry("guests", 5), Map.entry("moved", 2));
        assertThatThrowsUnsupported(() -> details.counts().put("x", 1));
        assertThat(AuditDetails.none().isEmpty()).isTrue();
        assertThat(details.isEmpty()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "member", "Guest", "GUEST MEMBER", "alice@example.test", "_GUEST"})
    void targetTypeMustBeAnUpperCaseIdentifier(String type) {
        assertThatIllegalArgumentException().isThrownBy(() -> new TargetRef(type, UUID.randomUUID()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "Lifecycle", "wedding lifecycle", "job@example.test", "-purge"})
    void systemJobMustBeKebabCase(String job) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Actor.System(job));
    }

    @Test
    void entryRequiresEveryComponent() {
        Actor actor = new Actor.User(UserId.of(UUID.randomUUID()));
        assertThatNullPointerException().isThrownBy(() -> new AuditEntry(null, actor, AuditAction.GUEST_DELETED,
                Optional.empty(), AuditDetails.none()));
        assertThatNullPointerException().isThrownBy(() -> new AuditEntry(Optional.empty(), actor, null,
                Optional.empty(), AuditDetails.none()));
        assertThatNullPointerException().isThrownBy(() -> new AuditEntry(Optional.empty(), actor, AuditAction.GUEST_DELETED,
                Optional.empty(), null));
    }

    /** Stored by name and checked by ck_audit_entry_action (^[A-Z_]{3,64}$). */
    @Test
    void everyActionNameFitsTheColumnCheck() {
        assertThat(AuditAction.values()).allSatisfy(a -> assertThat(a.name()).matches("[A-Z_]{3,64}"));
        assertThat(AuditAction.values()).extracting(Enum::name).contains(
                "MEMBER_ROLE_CHANGED", "MEMBER_REMOVED", "INVITE_CREATED", "INVITE_REVOKED", "INVITE_ACCEPTED",
                "WEDDING_CANCELLED", "WEDDING_DELETED");
    }

    private static void assertThatThrowsUnsupported(Runnable action) {
        org.assertj.core.api.Assertions.assertThatThrownBy(action::run).isInstanceOf(UnsupportedOperationException.class);
    }
}
