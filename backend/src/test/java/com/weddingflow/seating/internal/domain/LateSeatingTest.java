package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.seating.internal.domain.LateSeating.LateGuest;
import com.weddingflow.seating.internal.domain.LateSeating.Outcome;
import com.weddingflow.seating.internal.domain.LateSeating.Seat;
import com.weddingflow.seating.internal.domain.LateSeating.TableRoom;
import com.weddingflow.shared.GuestId;

/** D-124: where a late attendee goes, as a pure function. */
class LateSeatingTest {

    static final GuestId DANA = id(1);
    static final GuestId AVI = id(2);
    static final GuestId NOA = id(3);
    static final GuestId BABY = id(4);
    static final GuestId PLUS = id(5);
    static final GuestId PLUS_OF_LATE = id(6);
    static final UUID T1 = new UUID(0, 101);
    static final UUID T2 = new UUID(0, 102);
    static final UUID T3 = new UUID(0, 103);

    final List<FamilyMember> household = List.of(new FamilyMember(DANA, false), new FamilyMember(AVI, false),
            new FamilyMember(NOA, false), new FamilyMember(BABY, true), new FamilyMember(PLUS, false),
            new FamilyMember(PLUS_OF_LATE, false));

    @Test
    void joinsTheTableWithMostOfTheFamilyWhenThereIsRoom() {
        Outcome o = LateSeating.place(List.of(late(NOA)), household, Map.of(DANA, T2, AVI, T1, BABY, T1),
                rooms(room(T1, 1, 10, 2), room(T2, 2, 10, 1)));
        assertThat(o.seated()).as("Avi at T1 vs Dana at T2: a tie (infants don't count), T1 has the lower number")
                .containsExactly(new Seat(NOA, T1, true));
        assertThat(o.waiting()).isEmpty();
    }

    @Test
    void waitsWhenTheTableIsFull() {
        Outcome o = LateSeating.place(List.of(late(NOA)), household, Map.of(DANA, T1),
                rooms(room(T1, 1, 4, 4)));
        assertThat(o.seated()).isEmpty();
        assertThat(o.waiting()).containsExactly(NOA);
    }

    @Test
    void aPlusOneGoesToTheBringersTableOrFollowsALateBringer() {
        Map<GuestId, java.util.UUID> seats = Map.of(DANA, T3, AVI, T1, NOA, T1);
        Outcome o = LateSeating.place(List.of(plusOne(PLUS, DANA)), household, seats,
                rooms(room(T1, 1, 10, 2), room(T3, 3, 10, 1)));
        assertThat(o.seated()).containsExactly(new Seat(PLUS, T3, true));

        Outcome chained = LateSeating.place(List.of(late(DANA), plusOne(PLUS_OF_LATE, DANA)), household,
                Map.of(AVI, T1), rooms(room(T1, 1, 3, 1)));
        assertThat(chained.seated()).extracting(Seat::guest).containsExactlyInAnyOrder(DANA, PLUS_OF_LATE);
    }

    @Test
    void theGroupForOneTableIsSeatedTogetherOrWaitsTogether() {
        Outcome o = LateSeating.place(List.of(late(NOA), late(AVI)), household, Map.of(DANA, T1),
                rooms(room(T1, 1, 2, 1)));
        assertThat(o.seated()).isEmpty();
        assertThat(o.waiting()).containsExactlyInAnyOrder(NOA, AVI);
    }

    @Test
    void aSeatlessInfantAlwaysFitsWithFamily() {
        Outcome o = LateSeating.place(List.of(new LateGuest(BABY, false, true, Optional.empty())), household,
                Map.of(DANA, T1), rooms(room(T1, 1, 1, 1)));
        assertThat(o.seated()).containsExactly(new Seat(BABY, T1, false));
    }

    @Test
    void nobodySeatedOrOnlyAnInfantSeatedIsNoFamilyTable() {
        assertThat(LateSeating.place(List.of(late(NOA)), household, Map.of(), rooms(room(T1, 1, 10, 0))).waiting())
                .containsExactly(NOA);
        assertThat(LateSeating.place(List.of(late(NOA)), household, Map.of(BABY, T1), rooms(room(T1, 1, 10, 1)))
                .waiting()).containsExactly(NOA);
    }

    @Test
    void aFamilyTableThatWasNotLockedIsNotUsed() {
        Outcome o = LateSeating.place(List.of(late(NOA)), household, Map.of(DANA, T2), rooms(room(T1, 1, 10, 0)));
        assertThat(o.waiting()).containsExactly(NOA);
    }

    private static GuestId id(long n) {
        return GuestId.of(new UUID(0, n));
    }

    private static LateGuest late(GuestId g) {
        return new LateGuest(g, true, false, Optional.empty());
    }

    private static LateGuest plusOne(GuestId g, GuestId bringer) {
        return new LateGuest(g, true, false, Optional.of(bringer));
    }

    private static TableRoom room(UUID id, int number, int capacity, int taken) {
        return new TableRoom(id, number, capacity, taken);
    }

    private static Map<UUID, TableRoom> rooms(TableRoom... rooms) {
        Map<UUID, TableRoom> m = new java.util.HashMap<>();
        for (TableRoom r : rooms) {
            m.put(r.id(), r);
        }
        return m;
    }
}
