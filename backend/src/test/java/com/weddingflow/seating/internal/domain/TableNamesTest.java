package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.TableNames.Name;
import com.weddingflow.seating.internal.domain.TableNames.Seated;
import com.weddingflow.seating.internal.domain.TableNames.Seed;
import com.weddingflow.seating.internal.domain.TableNames.Source;

/** D-97 automatic names (SEAT-13). */
class TableNamesTest {

    static final UUID COHEN = UUID.fromString("00000000-0000-7000-8000-000000000001");
    static final UUID LEVI = UUID.fromString("00000000-0000-7000-8000-000000000002");
    static final UUID MIZRAHI = UUID.fromString("00000000-0000-7000-8000-000000000003");
    static final UUID PERETZ = UUID.fromString("00000000-0000-7000-8000-000000000004");
    static final UUID SCHOOL = UUID.fromString("00000000-0000-7000-8000-0000000000aa");

    @Test
    void aCustomNameWinsAndStaysFixed() {
        Name name = TableNames.of("Family", 3, null, guests(COHEN, "Cohen", 2));
        assertThat(name).isEqualTo(new Name("Family", Source.CUSTOM, List.of()));
    }

    @Test
    void anEmptyTableWithoutAGroupIsNumberedOnly() {
        assertThat(TableNames.of(null, 7, null, List.of())).isEqualTo(new Name("Table 7", Source.NUMBER, List.of()));
    }

    @Test
    void householdsAreJoinedBiggestFirstAndCappedAfterTwo() {
        List<Seated> seated = new ArrayList<>(guests(LEVI, "Levi", 1));
        seated.addAll(guests(COHEN, "Cohen", 3));
        assertThat(TableNames.of(null, 1, null, seated).display()).isEqualTo("Cohen & Levi");

        seated.addAll(guests(MIZRAHI, "Mizrahi", 1));
        seated.addAll(guests(PERETZ, "Peretz", 1));
        Name four = TableNames.of(null, 1, null, seated);
        assertThat(four.display()).isEqualTo("Cohen, Levi +2");
        assertThat(four.groups()).containsExactly("Cohen", "Levi", "Mizrahi", "Peretz");
        assertThat(four.source()).isEqualTo(Source.GROUPS);
    }

    @Test
    void aTagTablesTaggedGuestsAreCalledAfterTheTagAndOthersAfterTheirHousehold() {
        Seed seed = new Seed(SCHOOL, "School friends", 2);
        List<Seated> seated = new ArrayList<>();
        seated.add(new Seated(UUID.randomUUID(), MIZRAHI, "Mizrahi", Set.of(SCHOOL)));
        seated.add(new Seated(UUID.randomUUID(), PERETZ, "Peretz", Set.of(SCHOOL)));
        assertThat(TableNames.of(null, 4, seed, seated).display()).isEqualTo("School friends 2");

        seated.addAll(guests(COHEN, "Cohen", 3));
        assertThat(TableNames.of(null, 4, seed, seated).display()).isEqualTo("School friends 2 & Cohen");
    }

    @Test
    void anEmptyTagTableKeepsTheTagsNameAndAGoneTagIsIgnored() {
        assertThat(TableNames.of(null, 4, new Seed(SCHOOL, "School friends", null), List.of()).display())
                .isEqualTo("School friends");
        Name gone = TableNames.of(null, 4, new Seed(SCHOOL, null, 1),
                List.of(new Seated(UUID.randomUUID(), COHEN, "Cohen", Set.of(SCHOOL))));
        assertThat(gone.display()).isEqualTo("Cohen");
    }

    @Test
    void theTagGroupDisappearsWhenNoTaggedGuestIsLeft() {
        Seed seed = new Seed(SCHOOL, "School friends", null);
        assertThat(TableNames.of(null, 4, seed, guests(COHEN, "Cohen", 2)).display()).isEqualTo("Cohen");
    }

    @Test
    void tiesAreBrokenByNameThenId() {
        List<Seated> seated = new ArrayList<>(guests(LEVI, "levi", 1));
        seated.addAll(guests(COHEN, "Cohen", 1));
        assertThat(TableNames.of(null, 1, null, seated).display()).isEqualTo("Cohen & levi");
    }

    private static List<Seated> guests(UUID household, String name, int n) {
        List<Seated> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new Seated(UUID.randomUUID(), household, name, Set.of()));
        }
        return out;
    }
}
