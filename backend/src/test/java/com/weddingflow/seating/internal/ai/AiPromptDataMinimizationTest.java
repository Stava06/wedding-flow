package com.weddingflow.seating.internal.ai;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.shared.WeddingId;

/**
 * D-102, THREAT_MODEL TM-I16: dietary notes and meal choices can't reach the AI prompt, because
 * {@code seating} never reads them. {@code SuggestionPromptTest} and {@code SeatingSuggestionIT}
 * check names, emails, phones and notes in the prompt text; this pins the structural half for the
 * RSVP data: the only port types that carry a meal or a dietary note ({@code RsvpExportAnswer},
 * {@code RsvpTotals}) are out of {@code seating}'s reach, and the AI package doesn't call the name
 * readers at all (the rule and pin labels that need names are built in {@code app}, for the UI).
 */
class AiPromptDataMinimizationTest {

    private static final JavaClasses SEATING = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.weddingflow.seating");

    @Test
    void seating_never_reads_meal_choices_or_dietary_notes() {
        noClasses().that().resideInAPackage("com.weddingflow.seating..")
                .should().dependOnClassesThat().belongToAnyOf(RsvpQueries.RsvpExportAnswer.class,
                        RsvpQueries.RsvpTotals.class)
                .orShould().callMethod(RsvpQueries.class, "answersForExport",
                        WeddingId.class)
                .orShould().callMethod(RsvpQueries.class, "totals", WeddingId.class)
                .because("D-102: no meal choice or dietary note may reach the AI seating suggestion")
                .check(SEATING);
    }

    @Test
    void the_ai_package_never_reads_a_guest_or_household_name() {
        noClasses().that().resideInAPackage("com.weddingflow.seating.internal.ai..")
                .should().callMethod(GuestSeating.SeatingGuest.class, "firstName")
                .orShould().callMethod(GuestSeating.SeatingGuest.class, "lastName")
                .orShould().callMethodWhere(target(name("householdNames")))
                .orShould().dependOnClassesThat().resideInAPackage("com.weddingflow.invitation..")
                .because("D-102: the prompt carries aliases (G1, H1, T1…), never a name")
                .check(SEATING);
    }
}
