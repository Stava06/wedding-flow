package com.weddingflow.dashboard.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;

/** SEAT-10 seating-chart format (API.md §B5): two sections, head and meal counts, formula guard. */
class SeatingCsvTest {

    static final UUID FISH = UUID.randomUUID();
    static final UUID BEEF = UUID.randomUUID();

    @Test
    void writesTheTableSectionThenAnEmptyLineThenTheGuestSection() {
        List<SeatingCsv.Table> tables = List.of(
                new SeatingCsv.Table(1, "Head table", 10, List.of(
                        new SeatingCsv.Guest("Dana Levi", AgeGroup.ADULT, true, Optional.of(FISH), "Fish", "No nuts"),
                        new SeatingCsv.Guest("Ori Levi", AgeGroup.CHILD, true, Optional.of(BEEF), "Beef", ""),
                        new SeatingCsv.Guest("Tom Levi", AgeGroup.INFANT, false, Optional.empty(), "", ""),
                        new SeatingCsv.Guest("Mia Levi", AgeGroup.INFANT, true, Optional.empty(), "", ""))),
                new SeatingCsv.Table(2, "=Garden", 8, List.of(
                        new SeatingCsv.Guest("+Avi", AgeGroup.ADULT, true, Optional.of(FISH), "Fish", "@x"))),
                new SeatingCsv.Table(3, "Table 3", 12, List.of()));

        String csv = new String(SeatingCsv.write(tables, List.of(new SeatingCsv.MealColumn(FISH, "Fish"),
                new SeatingCsv.MealColumn(BEEF, "-Beef"))), StandardCharsets.UTF_8);

        assertThat(csv).isEqualTo("\uFEFF"
                + "table_number,table_name,capacity,seats_taken,adults,children,infants_with_seat,infants_on_lap,"
                + "meal: Fish,meal: -Beef,no_meal\r\n"
                + "1,Head table,10,3,1,1,1,1,1,1,2\r\n"
                + "2,'=Garden,8,1,1,0,0,0,1,0,0\r\n"
                + "3,Table 3,12,0,0,0,0,0,0,0,0\r\n"
                + "\r\n"
                + "table_number,table_name,guest_name,age_group,takes_seat,meal,dietary_notes\r\n"
                + "1,Head table,Dana Levi,ADULT,true,Fish,No nuts\r\n"
                + "1,Head table,Ori Levi,CHILD,true,Beef,\r\n"
                + "1,Head table,Tom Levi,INFANT,false,,\r\n"
                + "1,Head table,Mia Levi,INFANT,true,,\r\n"
                + "2,'=Garden,'+Avi,ADULT,true,Fish,'@x\r\n");
    }

    @Test
    void aMealNameThatLooksLikeAFormulaIsGuardedInTheGuestSection() {
        String csv = new String(SeatingCsv.write(
                List.of(new SeatingCsv.Table(1, "T", 2, List.of(
                        new SeatingCsv.Guest("A", AgeGroup.ADULT, true, Optional.of(FISH), "=Fish", "")))),
                List.of(new SeatingCsv.MealColumn(FISH, "=Fish"))), StandardCharsets.UTF_8);
        assertThat(csv).contains("1,T,A,ADULT,true,'=Fish,\r\n");
    }

    @Test
    void theGuestsToStringCarriesNoNameOrNotes() {
        assertThat(new SeatingCsv.Guest("Dana", AgeGroup.ADULT, true, Optional.empty(), "", "Sesame").toString())
                .doesNotContain("Dana", "Sesame");
    }
}
