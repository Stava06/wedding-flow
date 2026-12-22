package com.weddingflow.dashboard.internal.domain;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import de.siegmar.fastcsv.writer.CsvWriter;

import com.weddingflow.guest.AgeGroup;

/**
 * The SEAT-10 seating chart for the caterer or venue (API.md §B5): one file, two sections separated
 * by an empty line. First one row per table in number order with its head counts and meal counts,
 * then one row per seated guest. Same format as the guest export (D-49, D-72): RFC 4180, CRLF, UTF-8
 * with a byte-order mark, and every free-text cell guarded against formulas ({@link GuestCsv#cell}).
 */
public final class SeatingCsv {

    public static final List<String> TABLE_COLUMNS_BEFORE_MEALS = List.of("table_number", "table_name", "capacity",
            "seats_taken", "adults", "children", "infants_with_seat", "infants_on_lap");
    public static final String NO_MEAL = "no_meal";
    public static final List<String> GUEST_COLUMNS = List.of("table_number", "table_name", "guest_name", "age_group",
            "takes_seat", "meal", "dietary_notes");

    /** A meal column: an active option, or a retired one some seated guest still has (WED-5). */
    public record MealColumn(UUID id, String name) {
    }

    /** A seated guest; {@code dietaryNotes} is empty when there are none (and for an erased guest, PRV-3). */
    public record Guest(String name, AgeGroup ageGroup, boolean takesSeat, Optional<UUID> mealId, String meal,
                        String dietaryNotes) {

        @Override
        public String toString() {   // never the name or the notes (PII, PRV-1)
            return "Guest[ageGroup=" + ageGroup + ", takesSeat=" + takesSeat + "]";
        }
    }

    /** A table with its guests in display order. */
    public record Table(int number, String name, int capacity, List<Guest> guests) {

        public Table {
            guests = List.copyOf(guests);
        }
    }

    private static final String BOM = "\uFEFF";

    private SeatingCsv() {
    }

    public static byte[] write(List<Table> tables, List<MealColumn> meals) {
        StringWriter out = new StringWriter();
        out.write(BOM);
        try (CsvWriter csv = CsvWriter.builder().build(out)) {
            writeTables(csv, tables, meals);
            csv.writeRecord().endRecord();   // an empty line between the sections (no fields: no quotes)
            writeGuests(csv, tables);
        } catch (IOException e) {
            throw new UncheckedIOException(e);   // a StringWriter doesn't fail
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void writeTables(CsvWriter csv, List<Table> tables, List<MealColumn> meals) {
        List<String> header = new ArrayList<>(TABLE_COLUMNS_BEFORE_MEALS);
        meals.forEach(m -> header.add(GuestCsv.cell("meal: " + m.name())));
        header.add(NO_MEAL);
        csv.writeRecord(header);
        for (Table table : tables) {
            List<Guest> guests = table.guests();
            List<String> row = new ArrayList<>(List.of(
                    Integer.toString(table.number()),
                    GuestCsv.cell(table.name()),
                    Integer.toString(table.capacity()),
                    count(guests.stream().filter(Guest::takesSeat).count()),
                    count(guests.stream().filter(g -> g.ageGroup() == AgeGroup.ADULT).count()),
                    count(guests.stream().filter(g -> g.ageGroup() == AgeGroup.CHILD).count()),
                    count(guests.stream().filter(g -> g.ageGroup() == AgeGroup.INFANT && g.takesSeat()).count()),
                    count(guests.stream().filter(g -> g.ageGroup() == AgeGroup.INFANT && !g.takesSeat()).count())));
            for (MealColumn meal : meals) {
                row.add(count(guests.stream().filter(g -> g.mealId().filter(meal.id()::equals).isPresent()).count()));
            }
            row.add(count(guests.stream().filter(g -> g.mealId().isEmpty()).count()));
            csv.writeRecord(row);
        }
    }

    private static void writeGuests(CsvWriter csv, List<Table> tables) {
        csv.writeRecord(GUEST_COLUMNS);
        for (Table table : tables) {
            for (Guest guest : table.guests()) {
                csv.writeRecord(List.of(
                        Integer.toString(table.number()),
                        GuestCsv.cell(table.name()),
                        GuestCsv.cell(guest.name()),
                        guest.ageGroup().name(),
                        Boolean.toString(guest.takesSeat()),
                        GuestCsv.cell(guest.meal()),
                        GuestCsv.cell(guest.dietaryNotes())));
            }
        }
    }

    private static String count(long n) {
        return Long.toString(n);
    }
}
