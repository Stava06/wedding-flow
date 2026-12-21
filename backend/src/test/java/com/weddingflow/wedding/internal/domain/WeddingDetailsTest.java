package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/** WED-1 validation (API.md §B3, DBD §4.2) and the field codes of PROBLEM_TYPES §5. */
class WeddingDetailsTest {

    /** 2027-03-01T22:30Z: already 2 March in Jerusalem (UTC+2), still 1 March in UTC. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-03-01T22:30:00Z"), ZoneOffset.UTC);

    private static WeddingDetails valid() {
        return new WeddingDetails("Dana & Noa", "Dana", "Noa", LocalDate.parse("2027-06-01"), LocalTime.of(19, 30),
                "Asia/Jerusalem", "Venue", "Address", "ILS", LocalDate.parse("2027-05-01"), 120, "he", "Hi", "dana.noa@example.test");
    }

    private static WeddingDetails with(String displayName, LocalDate eventDate, String timeZone, String currency,
                                       LocalDate rsvpDeadline, Integer count, String locale, String message) {
        return new WeddingDetails(displayName, "Dana", null, eventDate, null, timeZone, null, null, currency,
                rsvpDeadline, count, locale, message, null);
    }

    @Test
    void aValidWeddingPasses() {
        assertThatCode(() -> valid().validate(true, CLOCK)).doesNotThrowAnyException();
    }

    @Test
    void textIsTrimmedNfcNormalizedAndBlankOptionalsBecomeNull() {
        WeddingDetails d = new WeddingDetails("  Cafe\u0301 \r\n", " Dana ", "  ", LocalDate.parse("2027-06-01"),
                LocalTime.of(19, 30, 42, 5), " UTC ", "", " ", " ILS ", null, null, " en ", "line1\r\nline2 ", "  ");
        assertThat(d.displayName()).isEqualTo("Caf\u00e9");
        assertThat(d.partner1Name()).isEqualTo("Dana");
        assertThat(d.partner2Name()).isNull();
        assertThat(d.venueName()).isNull();
        assertThat(d.venueAddress()).isNull();
        assertThat(d.timeZone()).isEqualTo("UTC");
        assertThat(d.currency()).isEqualTo("ILS");
        assertThat(d.locale()).isEqualTo("en");
        assertThat(d.invitationMessage()).isEqualTo("line1\nline2");
        assertThat(d.startTime()).isEqualTo(LocalTime.of(19, 30));
        assertThat(d.contactEmail()).isNull();
    }

    @Test
    void requiredFieldsAreReportedTogether() {
        WeddingDetails d = new WeddingDetails(" ", null, null, null, null, null, null, null, null, null, null, null,
                null, null);
        assertThat(codes(d, true)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "/displayName", "REQUIRED", "/partner1Name", "REQUIRED", "/eventDate", "REQUIRED",
                "/timeZone", "REQUIRED", "/currency", "REQUIRED", "/locale", "REQUIRED"));
    }

    @Test
    void zonesMustBeRegionIdsAndCurrenciesIso4217() {
        assertThat(codes(with("W", LocalDate.parse("2027-06-01"), "+02:00", "ils", null, null, "fr", null), true))
                .containsExactlyInAnyOrderEntriesOf(Map.of("/timeZone", "INVALID_TIME_ZONE",
                        "/currency", "INVALID_CURRENCY", "/locale", "UNKNOWN_VALUE"));
        assertThat(codes(with("W", LocalDate.parse("2027-06-01"), "Mars/Base", "XYZ", null, null, "en", null), true))
                .containsEntry("/timeZone", "INVALID_TIME_ZONE").containsEntry("/currency", "INVALID_CURRENCY");
        assertThat(codes(with("W", LocalDate.parse("2027-06-01"), "Europe/London", "EUR", null, null, "en", null),
                true)).isEmpty();
    }

    @Test
    void lengthsRangesAndControlCharacters() {
        String name201 = "x".repeat(201);
        assertThat(codes(with(name201, LocalDate.parse("2027-06-01"), "UTC", "ILS", null, 5001, "en",
                "m".repeat(2001)), true)).containsExactlyInAnyOrderEntriesOf(Map.of("/displayName", "TOO_LONG",
                "/expectedGuestCount", "OUT_OF_RANGE", "/invitationMessage", "TOO_LONG"));
        // 200 code points that are 400 UTF-16 chars still fit.
        assertThat(codes(with("\uD83D\uDC8D".repeat(200), LocalDate.parse("2027-06-01"), "UTC", "ILS", null, -0, "en",
                null), true)).isEmpty();
        assertThat(codes(with("W", LocalDate.parse("2027-06-01"), "UTC", "ILS", null, -1, "en", "a\u0007b"), true))
                .containsExactlyInAnyOrderEntriesOf(Map.of("/expectedGuestCount", "OUT_OF_RANGE",
                        "/invitationMessage", "INVALID_CHARACTERS"));
        // A line feed is allowed in the invitation message only.
        assertThat(codes(with("a\nb", LocalDate.parse("2027-06-01"), "UTC", "ILS", null, null, "en", "a\nb"), true))
                .containsExactly(Map.entry("/displayName", "INVALID_CHARACTERS"));
    }

    @Test
    void theDeadlineMayNotFollowTheEvent() {
        LocalDate event = LocalDate.parse("2027-06-01");
        assertThat(codes(with("W", event, "UTC", "ILS", event.plusDays(1), null, "en", null), true))
                .containsExactly(Map.entry("/rsvpDeadline", "DEADLINE_AFTER_EVENT"));
        assertThat(codes(with("W", event, "UTC", "ILS", event, null, "en", null), true)).isEmpty();
    }

    @Test
    void onCreateTheEventDateIsCheckedAgainstTodayInTheWeddingsZone() {
        LocalDate march1 = LocalDate.parse("2027-03-01");
        // Still 1 March in UTC: today is fine.
        assertThat(codes(with("W", march1, "UTC", "ILS", null, null, "en", null), true)).isEmpty();
        // Already 2 March in Jerusalem: 1 March is in the past there.
        assertThat(codes(with("W", march1, "Asia/Jerusalem", "ILS", null, null, "en", null), true))
                .containsExactly(Map.entry("/eventDate", "DATE_IN_PAST"));
        // An edit may keep a past date.
        assertThat(codes(with("W", march1.minusYears(1), "UTC", "ILS", null, null, "en", null), false)).isEmpty();
    }

    /** D-85: the couple's contact email is optional, trimmed, keeps its case, and must be one address. */
    @Test
    void theContactEmailIsOptionalAndMustBeOneAddress() {
        WeddingDetails ok = new WeddingDetails("W", "Dana", null, LocalDate.parse("2027-06-01"), null, "UTC", null, null,
                "ILS", null, null, "en", null, " Dana@Example.test ");
        assertThat(ok.contactEmail()).isEqualTo("Dana@Example.test");
        assertThat(codes(ok, true)).isEmpty();
        WeddingDetails bad = new WeddingDetails("W", "Dana", null, LocalDate.parse("2027-06-01"), null, "UTC", null,
                null, "ILS", null, null, "en", null, "a@example.test, b@example.test");
        assertThat(codes(bad, true)).containsExactly(Map.entry("/contactEmail", "INVALID_EMAIL"));
    }

    @Test
    void validationFailuresAreA400ValidationFailedProblem() {
        DomainProblem problem = catchThrowableOfType(DomainProblem.class,
                () -> with("", LocalDate.parse("2027-06-01"), "UTC", "ILS", null, null, "en", null).validate(true, CLOCK));
        assertThat(problem.type()).isEqualTo(ProblemType.VALIDATION_FAILED);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> codes(WeddingDetails details, boolean creating) {
        DomainProblem problem = catchThrowableOfType(DomainProblem.class, () -> details.validate(creating, CLOCK));
        if (problem == null) {
            return Map.of();
        }
        return ((List<Map<String, Object>>) problem.extensions().get("errors")).stream()
                .collect(Collectors.toMap(e -> (String) e.get("pointer"), e -> (String) e.get("code")));
    }
}
