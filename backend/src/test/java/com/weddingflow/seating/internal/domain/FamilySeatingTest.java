package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.shared.GuestId;

/** D-111: the infant-with-family rule as pure functions. */
class FamilySeatingTest {

    static final GuestId DANA = GuestId.of(UUID.fromString("00000000-0000-0000-0000-000000000001"));
    static final GuestId AVI = GuestId.of(UUID.fromString("00000000-0000-0000-0000-000000000002"));
    static final GuestId BABY = GuestId.of(UUID.fromString("00000000-0000-0000-0000-000000000003"));
    static final GuestId TINY = GuestId.of(UUID.fromString("00000000-0000-0000-0000-000000000004"));
    static final UUID T1 = UUID.randomUUID();
    static final UUID T2 = UUID.randomUUID();

    final List<FamilyMember> cohens = List.of(new FamilyMember(DANA, false), new FamilyMember(AVI, false),
            new FamilyMember(BABY, true), new FamilyMember(TINY, true));

    @Test
    void anInfantSitsOnlyWhereFamilySits() {
        assertThat(FamilySeating.infantMaySitAt(cohens, Map.of(), T1)).isFalse();
        assertThat(FamilySeating.infantMaySitAt(cohens, Map.of(DANA, T1), T1)).isTrue();
        assertThat(FamilySeating.infantMaySitAt(cohens, Map.of(DANA, T1, TINY, T2), T2))
                .as("another infant is no family to sit with").isFalse();
    }

    @Test
    void anInfantsOnlyHouseholdIsExempt() {
        List<FamilyMember> twins = List.of(new FamilyMember(BABY, true), new FamilyMember(TINY, true));
        assertThat(FamilySeating.hasFamily(twins)).isFalse();
        assertThat(FamilySeating.infantMaySitAt(twins, Map.of(), T1)).isTrue();
    }

    @Test
    void theInfantsFollowTheLastFamilyMemberAtTheTable() {
        Map<GuestId, UUID> seats = Map.of(DANA, T1, AVI, T1, BABY, T1, TINY, T2);
        assertThat(FamilySeating.followers(cohens, seats, DANA, T1)).as("Avi stays").isEmpty();
        assertThat(FamilySeating.followers(cohens, Map.of(DANA, T1, AVI, T2, BABY, T1, TINY, T1), DANA, T1))
                .containsExactly(BABY, TINY);
        assertThat(FamilySeating.followers(cohens, Map.of(DANA, T1, BABY, T1), BABY, T1))
                .as("an infant leaving takes nobody").isEmpty();
    }

    @Test
    void aBulkUnseatTakesTheInfantsItLeavesAlone() {
        Map<GuestId, UUID> seats = Map.of(DANA, T1, AVI, T2, BABY, T1, TINY, T2);
        assertThat(FamilySeating.leftAlone(cohens, seats, Set.of(DANA))).containsExactly(BABY);
        assertThat(FamilySeating.leftAlone(cohens, seats, Set.of(DANA, AVI))).containsExactly(BABY, TINY);
        assertThat(FamilySeating.leftAlone(cohens, Map.of(DANA, T1, AVI, T1, BABY, T1), Set.of(DANA)))
                .as("Avi stays with the baby").isEmpty();
        assertThat(FamilySeating.leftAlone(cohens, seats, Set.of(DANA, BABY)))
                .as("a leaving infant isn't listed twice").isEmpty();
        assertThat(FamilySeating.leftAlone(cohens, Map.of(DANA, T1, TINY, T2), Set.of(DANA)))
                .as("an infant already alone elsewhere isn't touched").isEmpty();
    }
}
