package com.weddingflow.guest.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrors;

/** Field rules of API.md §A4 and §B4 (D-19 needsSeat, E.164, lengths) and the search term (G-4). */
class FieldsTest {

    @Test
    void needsSeatDefaultsByAgeGroupAndIsFalseOnlyForInfants() {
        FieldErrors errors = new FieldErrors();
        assertThat(Fields.needsSeat(AgeGroup.ADULT, null, "/needsSeat", errors)).isTrue();
        assertThat(Fields.needsSeat(AgeGroup.INFANT, null, "/needsSeat", errors)).isFalse();
        assertThat(Fields.needsSeat(AgeGroup.INFANT, true, "/needsSeat", errors)).isTrue();
        assertThat(errors.isEmpty()).isTrue();
        Fields.needsSeat(AgeGroup.CHILD, false, "/needsSeat", errors);
        assertThat(codes(errors)).containsExactly(Map.entry("/needsSeat", "NEEDS_SEAT_REQUIRED"));
    }

    @Test
    void guestFieldsCollectEveryProblemUnderItsPrefix() {
        FieldErrors errors = new FieldErrors();
        GuestFields.of(" ", "x".repeat(101), null, null, "not-an-email", "050-1234567", "a\u0007b", "/guests/2",
                errors);
        assertThat(codes(errors)).containsExactly(
                Map.entry("/guests/2/firstName", "REQUIRED"),
                Map.entry("/guests/2/lastName", "TOO_LONG"),
                Map.entry("/guests/2/email", "INVALID_EMAIL"),
                Map.entry("/guests/2/phone", "INVALID_PHONE"),
                Map.entry("/guests/2/notes", "INVALID_CHARACTERS"));
    }

    @Test
    void validFieldsAreNormalized() {
        FieldErrors errors = new FieldErrors();
        GuestFields fields = GuestFields.of(" Dana ", " ", AgeGroup.CHILD, null, " dana@example.test ",
                "+972501234567", "line one\nline two", "", errors);
        assertThat(errors.isEmpty()).isTrue();
        assertThat(fields).isEqualTo(new GuestFields("Dana", null, AgeGroup.CHILD, true, "dana@example.test",
                "+972501234567", "line one\nline two"));
    }

    @Test
    void allowanceIsZeroToTen() {
        FieldErrors errors = new FieldErrors();
        assertThat(Fields.allowance(null, "/a", errors)).isZero();
        assertThat(Fields.allowance(10, "/a", errors)).isEqualTo(10);
        Fields.allowance(11, "/a", errors);
        assertThat(codes(errors)).containsExactly(Map.entry("/a", "OUT_OF_RANGE"));
    }

    @Test
    void searchTermIsTwoToHundredCharactersAndNormalized() {
        assertThat(SearchTerm.of("  Leví ").key()).isEqualTo("levi");
        assertThat(SearchTerm.of("Le").matches("Shira LEVI")).isTrue();
        assertThatThrownBy(() -> SearchTerm.of("a")).isInstanceOf(DomainProblem.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(Map.entry("/q", "TOO_SHORT")));
        assertThatThrownBy(() -> SearchTerm.of("x".repeat(101))).isInstanceOf(DomainProblem.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(Map.entry("/q", "TOO_LONG")));
        assertThatThrownBy(() -> SearchTerm.of(null)).isInstanceOf(DomainProblem.class)
                .satisfies(e -> assertThat(code(e)).isEqualTo(Map.entry("/q", "REQUIRED")));
    }

    private static List<Map.Entry<String, String>> codes(FieldErrors errors) {
        try {
            errors.throwIfAny();
        } catch (DomainProblem problem) {
            return entries(problem);
        }
        return List.of();
    }

    private static Map.Entry<String, String> code(Throwable problem) {
        return entries((DomainProblem) problem).getFirst();
    }

    @SuppressWarnings("unchecked")
    private static List<Map.Entry<String, String>> entries(DomainProblem problem) {
        return ((List<Map<String, Object>>) problem.extensions().get("errors")).stream()
                .map(e -> Map.entry((String) e.get("pointer"), (String) e.get("code")))
                .toList();
    }
}
