package com.weddingflow.dashboard.internal.domain;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import de.siegmar.fastcsv.writer.CsvWriter;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestQueries.GuestExportRow;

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
            "notes", "rsvp_status", "meal", "dietary_notes", "table", "origin");

    /** Until answers exist (slice 7.5) every guest is unanswered. */
    static final String NO_ANSWER = "NO_ANSWER";

    private static final String BOM = "\uFEFF";

    private GuestCsv() {
    }

    public static byte[] write(List<GuestExportRow> rows) {
        StringWriter out = new StringWriter();
        out.write(BOM);
        try (CsvWriter csv = CsvWriter.builder().build(out)) {
            write(csv, rows);
        } catch (IOException e) {
            throw new UncheckedIOException(e);   // a StringWriter doesn't fail
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void write(CsvWriter csv, List<GuestExportRow> rows) {
        csv.writeRecord(COLUMNS);
        for (GuestExportRow row : rows) {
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
                    NO_ANSWER,
                    "",
                    "",
                    "",
                    row.origin().name()));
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
