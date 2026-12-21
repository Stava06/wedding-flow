package com.weddingflow.guest.internal.importing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.internal.importing.ImportPreview.Duplicate;
import com.weddingflow.guest.internal.importing.ImportPreview.ExistingGuest;
import com.weddingflow.guest.internal.importing.ImportPreview.On;
import com.weddingflow.guest.internal.importing.ImportPreview.Status;
import com.weddingflow.guest.internal.importing.ImportRowValidator.CellError;
import com.weddingflow.guest.internal.importing.ImportRowValidator.Validated;

/** Row validation, duplicate warnings (GST-6), the tag cap in the preview, and the commit plan. */
class ImportPreviewTest {

    private static final String HEADER = "household,first_name,last_name,age_group,needs_seat,email,phone,tags,"
            + "household_email,household_phone,plus_one_allowance,notes\n";

    @Test
    void aValidRowIsNormalizedWithTheApiRules() {
        Validated v = ImportRowValidator.validate(row("  The Levis ,Dana , Levi,infant,FALSE,DANA@example.test,"
                + "+972501234567, Family ;;family; Friends ,,,3,\"two\nlines\""));

        assertThat(v.valid()).isTrue();
        assertThat(v.guest().household()).isEqualTo("The Levis");
        assertThat(v.guest().guest().firstName()).isEqualTo("Dana");
        assertThat(v.guest().guest().ageGroup()).isEqualTo(AgeGroup.INFANT);
        assertThat(v.guest().guest().needsSeat()).isFalse();
        assertThat(v.guest().guest().notes()).isEqualTo("two\nlines");
        assertThat(v.guest().tags()).containsExactly("Family", "Friends");
        assertThat(v.guest().plusOneAllowance()).isEqualTo(3);
    }

    @Test
    void errorsNameTheTemplateColumn() {
        Validated v = ImportRowValidator.validate(row(",x" + "y".repeat(100) + ",,ADULT,false,a@b,972,"
                + "t".repeat(51) + ",bad,+0,-1,"));

        assertThat(v.valid()).isFalse();
        assertThat(v.errors()).extracting(e -> e.column() + ":" + e.code()).containsExactlyInAnyOrder(
                "first_name:TOO_LONG", "needs_seat:NEEDS_SEAT_REQUIRED", "email:INVALID_EMAIL",
                "phone:INVALID_PHONE", "tags:TOO_LONG", "household_email:INVALID_EMAIL",
                "household_phone:INVALID_PHONE", "plus_one_allowance:OUT_OF_RANGE");
        assertThat(ImportRowValidator.validate(row("H,Dana\u0007,,,,,,,,,,")).errors())
                .containsExactly(new CellError("first_name", "INVALID_CHARACTERS"));
    }

    @Test
    void duplicatesMatchExistingGuestsAndEarlierRowsOnNormalizedKeys() {
        UUID existing = UUID.randomUUID();
        ImportPreview preview = ImportPreview.of(rows(
                        "A,Léví,Cohen,,,,,,,,,",
                        "B,Noa,,,,noa@example.test,+972 50,,,,,",
                        "C,Levi,cohen,,,NOA@example.test,,,,,,",
                        "D,,,,,,,,,,,"),
                List.of(new ExistingGuest(existing, "levi cohen", null, "97250")), Set.of());

        assertThat(preview.rows()).extracting(ImportPreview.Row::status)
                .containsExactly(Status.VALID, Status.ERROR, Status.VALID, Status.ERROR);
        assertThat(preview.rows().get(0).duplicates()).containsExactly(new Duplicate(On.NAME, existing, null));
        assertThat(preview.rows().get(2).duplicates()).containsExactly(new Duplicate(On.NAME, existing, null),
                new Duplicate(On.NAME, null, 1));
        ImportPreview.Counts counts = preview.counts();
        assertThat(counts).isEqualTo(new ImportPreview.Counts(4, 2, 2, 2));
    }

    @Test
    void rowsWithNewTagsPastTheCapAreErrors() {
        Set<String> existing = IntStream.range(0, 199).mapToObj(i -> "tag " + i).collect(Collectors.toSet());
        ImportPreview fits = ImportPreview.of(rows("A,Dana,,,,,,New;tag 1,,,,"), List.of(), existing);
        assertThat(fits.rows().getFirst().status()).isEqualTo(Status.VALID);

        ImportPreview over = ImportPreview.of(rows("A,Dana,,,,,,One,,,,", "B,Noa,,,,,,Two,,,,",
                "C,Avi,,,,,,TAG 1,,,,"), List.of(), existing);
        assertThat(over.rows()).extracting(ImportPreview.Row::status)
                .containsExactly(Status.ERROR, Status.ERROR, Status.VALID);
        assertThat(over.rows().getFirst().errors()).containsExactly(new CellError("tags", "LIMIT_REACHED"));
    }

    /** D-74: first non-empty value wins; each later row with a different value gets a warning naming it. */
    @Test
    void conflictingHouseholdValuesWarnOnTheLaterRows() {
        ImportPreview preview = ImportPreview.of(rows(
                "The Levis,Dana,,,,,,,,,,",
                "The Levis,Tom,,,,,,,levis@example.test,+972501234567,2,",
                "The Levis,Ari,,,,,,,LEVIS@example.test,+972509999999,3,",
                "The Cohens,Noa,,,,,,,other@example.test,,1,",
                "The Levis,Avi,,,,,,,,,2,"), List.of(), Set.of());

        assertThat(preview.rows().get(0).warnings()).isEmpty();
        assertThat(preview.rows().get(1).warnings()).isEmpty();
        assertThat(preview.rows().get(2).warnings()).containsExactly(
                new ImportPreview.Warning("household_phone", "HOUSEHOLD_VALUE_CONFLICT", "+972501234567", 2),
                new ImportPreview.Warning("plus_one_allowance", "HOUSEHOLD_VALUE_CONFLICT", "2", 2));
        assertThat(preview.rows().get(3).warnings()).as("another household").isEmpty();
        assertThat(preview.rows().get(4).warnings()).as("same value").isEmpty();

        ImportPlan.PlannedHousehold levis = ImportPlan.of(preview, Set.of()).households().getFirst();
        assertThat(levis.fields().contactPhone()).isEqualTo("+972501234567");
        assertThat(levis.fields().plusOneAllowance()).isEqualTo(2);
    }

    @Test
    void tagNamesFollowTheCreateTagRules() {
        assertThat(ImportRowValidator.validate(row("H,Dana,,,,,,ok;bad\u0007tag,,,,")).errors())
                .containsExactly(new CellError("tags", "INVALID_CHARACTERS"));
        assertThat(ImportRowValidator.validate(row("H,Dana,,,,,,a; ;b;,,,,")).guest().tags())
                .containsExactly("a", "b");
    }

    @Test
    void thePlanGroupsRowsIntoNewHouseholdsAndSkipsExcludedAndErrorRows() {
        ImportPreview preview = ImportPreview.of(rows(
                "The Levis,Dana,,,,,,Family,,,,",
                "The Cohens,Noa,,,,,,,,,1,",
                "The Levis,Tom,,,,,,family;Kids,levis@example.test,+972501234567,2,",
                ",Solo,Guest,,,solo@example.test,,,,,,",
                "The Levis,,,,,,,,,,,",
                "The Levis,Ari,,,,,,,other@example.test,,0,",
                "The Mizrahis,Avi,,,,,,Work,,,,"), List.of(), Set.of());

        ImportPlan plan = ImportPlan.of(preview, Set.of(7));

        assertThat(plan.rowsImported()).isEqualTo(5);
        assertThat(plan.households()).extracting(h -> h.fields().displayName())
                .as("a row without a household is a solo guest named after them (D-112)")
                .containsExactly("The Levis", "The Cohens", "Solo Guest");
        assertThat(plan.households().get(2).fields().contactEmail()).isEqualTo("solo@example.test");
        ImportPlan.PlannedHousehold levis = plan.households().getFirst();
        assertThat(levis.guests()).extracting(g -> g.guest().firstName()).containsExactly("Dana", "Tom", "Ari");
        assertThat(levis.fields().contactEmail()).isEqualTo("levis@example.test");
        assertThat(levis.fields().contactPhone()).isEqualTo("+972501234567");
        assertThat(levis.fields().plusOneAllowance()).isEqualTo(2);
        assertThat(plan.households().get(1).fields().plusOneAllowance()).isEqualTo(1);
        assertThat(plan.tagNames()).containsExactly("Family", "Kids");
    }

    private static ImportCsv.RawRow row(String line) {
        return rows(line).getFirst();
    }

    private static List<ImportCsv.RawRow> rows(String... lines) {
        return ImportCsv.parse((HEADER + String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
