package com.weddingflow.dashboard.internal.domain;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import de.siegmar.fastcsv.writer.CsvWriter;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestQueries.GuestExportRow;
import com.weddingflow.shared.GuestId;

/**
 * The GST-7 guest export (API.md §B5): the import template's columns, so a round trip works, plus
 * the read-only columns {@code rsvp_status}, {@code meal}, {@code dietary_notes}, {@code table},
 * {@code origin}. RFC 4180 via FastCSV (D-49), CRLF line ends, UTF-8 with a byte-order mark so
 * spreadsheet programs detect the encoding (Hebrew names, ACCESSIBILITY_AND_I18N; the import
 * strips it). Every cell that a spreadsheet would read as a formula is neutralized (LLD §3.8).
 */
public final class GuestCsv {

    public static final List<String> COLUMNS = List.of("household", "first_name", "last_name", "age_group",
            "needs_seat", "email", "phone", "tags", "household_email", "household_phone", "plus_one_allowance",
            "notes", "side", "relation", "closeness", "rsvp_status", "meal", "dietary_notes", "table", "origin", "guest_plus_one_allowance",
            "brought_by");

    /**
     * The read-only columns other modules own (GST-7): {@code rsvp_status} ({@code ATTENDING},
     * {@code DECLINED} or {@code NO_ANSWER}), the meal option's name, the dietary notes and the
     * table's name. Empty strings where there is nothing to say.
     */
    public record Answers(String rsvpStatus, String meal, String dietaryNotes, String table) {

        /** A guest with no stored answer and no seat. */
        public static final Answers NONE = new Answers("NO_ANSWER", "", "", "");

        @Override
        public String toString() {   // never the notes (PII, PRV-1)
            return "Answers[rsvpStatus=" + rsvpStatus + "]";
        }
    }

    private static final String BOM = "\uFEFF";

    private GuestCsv() {
    }

    /** Every guest unanswered and unseated (a wedding with no answers yet). */
    public static byte[] write(List<GuestExportRow> rows) {
        return write(rows, Map.of());
    }

    /** {@code answers} per guest; a guest without an entry gets {@link Answers#NONE}. */
    public static byte[] write(List<GuestExportRow> rows, Map<GuestId, Answers> answers) {
        StringWriter out = new StringWriter();
        out.write(BOM);
        try (CsvWriter csv = CsvWriter.builder().build(out)) {
            write(csv, rows, answers);
        } catch (IOException e) {
            throw new UncheckedIOException(e);   // a StringWriter doesn't fail
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void write(CsvWriter csv, List<GuestExportRow> rows, Map<GuestId, Answers> answers) {
        csv.writeRecord(COLUMNS);
        for (GuestExportRow row : rows) {
            Answers answer = answers.getOrDefault(row.guestId(), Answers.NONE);
            csv.writeRecord(List.of(
                    cell(row.household()),
                    cell(row.firstName()),
                    cell(row.lastName().orElse("")),
                    row.ageGroup().name(),
                    // Only meaningful for infants (D-19); the import rejects it for other age groups.
                    row.ageGroup() == AgeGroup.INFANT ? Boolean.toString(row.needsSeat()) : "",
                    cell(row.email().orElse("")),
                    cell(row.phone().orElse("")),
                    cell(String.join(";", row.tags())),
                    cell(row.householdEmail().orElse("")),
                    cell(row.householdPhone().orElse("")),
                    Integer.toString(row.plusOneAllowance()),
                    cell(row.notes().orElse("")),
                    // D-116: a built-in relation's code, or the couple's relation type name.
                    row.side().map(Enum::name).orElse(""),
                    cell(row.relation().orElse("")),
                    row.closeness().map(Enum::name).orElse(""),
                    answer.rsvpStatus(),
                    cell(answer.meal()),
                    cell(answer.dietaryNotes()),
                    cell(answer.table()),
                    row.origin().name(),
                    // D-106: the person's own allowance, and a plus-one's bringer ("Dana Levi" for "Dana Levi +1").
                    Integer.toString(row.guestPlusOneAllowance()),
                    cell(row.broughtBy().orElse(""))));
        }
    }

    /**
     * CSV injection (OWASP; LLD §3.8, GST-7): a cell starting with {@code =}, {@code +},
     * {@code -}, {@code @}, TAB or CR gets a leading {@code '}, so a spreadsheet shows it as text
     * instead of evaluating it. Applied to every free-text cell, including E.164 phone numbers
     * (which start with {@code +}).
     */
    public static String cell(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }
}
