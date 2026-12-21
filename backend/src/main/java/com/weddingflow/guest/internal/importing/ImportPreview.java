package com.weddingflow.guest.internal.importing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.guest.internal.domain.NormalizedKeys;
import com.weddingflow.guest.internal.domain.Tag;
import com.weddingflow.guest.internal.importing.ImportCsv.RawRow;
import com.weddingflow.guest.internal.importing.ImportRowValidator.CellError;
import com.weddingflow.guest.internal.importing.ImportRowValidator.ImportedGuest;
import com.weddingflow.guest.internal.importing.ImportRowValidator.Validated;
import com.weddingflow.shared.FieldErrorCode;

/**
 * The stored preview of an import batch ({@code import_batch.preview}, API.md §B5): every data row
 * with its raw template values, its errors and its duplicate warnings (GST-6). Duplicates are
 * warnings only: a row that matches an existing guest, or an earlier row, on the normalized name,
 * email or phone (GST-6 keys, {@link NormalizedKeys}) is still imported unless the user excludes
 * it. Matched guests are stored by id; their names are read when the rows are listed (G-8).
 */
public record ImportPreview(List<Row> rows) {

    public enum Status { VALID, ERROR }

    public enum On { NAME, EMAIL, PHONE }

    public record Duplicate(On on, UUID matchedGuestId, Integer matchedRowNo) {
    }

    /**
     * D-74: this row names a household value that differs from the one an earlier row of the same
     * household gave; the earlier value is kept ({@code keptValue}, from row {@code keptRowNo}).
     */
    public record Warning(String column, String code, String keptValue, int keptRowNo) {
    }

    /** The only warning code so far (API.md §B5, PROBLEM_TYPES §5). */
    public static final String HOUSEHOLD_VALUE_CONFLICT = "HOUSEHOLD_VALUE_CONFLICT";

    public record Row(int rowNo, Status status, Map<String, String> values, List<CellError> errors,
                      List<Duplicate> duplicates, List<Warning> warnings) {

        public RawRow raw() {
            return new RawRow(rowNo, values);
        }
    }

    /** An existing guest's GST-6 keys (one read per upload, LLD §6.2). */
    public record ExistingGuest(UUID id, String nameKey, String emailKey, String phoneKey) {
    }

    public record Counts(int rows, int valid, int errors, int duplicates) {
    }

    /**
     * Validates every row and finds the duplicates. Rows whose new tags would take the wedding past
     * {@value Tag#MAX_PER_WEDDING} tags are errors ({@code tags}, {@code LIMIT_REACHED}); the cap is
     * checked again under the wedding lock at commit.
     */
    public static ImportPreview of(List<RawRow> raw, List<ExistingGuest> existing, Set<String> existingTagKeys) {
        List<Validated> validated = raw.stream().map(ImportRowValidator::validate).toList();
        Set<String> newTags = new HashSet<>();
        validated.stream().filter(Validated::valid).forEach(v -> v.guest().tags().stream()
                .map(ImportRowValidator::tagKey).filter(k -> !existingTagKeys.contains(k)).forEach(newTags::add));
        boolean overCap = existingTagKeys.size() + newTags.size() > Tag.MAX_PER_WEDDING;

        Keys keys = new Keys(existing);
        HouseholdValues households = new HouseholdValues();
        List<Row> rows = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            RawRow r = raw.get(i);
            Validated v = validated.get(i);
            List<CellError> errors = new ArrayList<>(v.errors());
            if (v.valid() && overCap && v.guest().tags().stream()
                    .anyMatch(t -> !existingTagKeys.contains(ImportRowValidator.tagKey(t)))) {
                errors.add(new CellError("tags", FieldErrorCode.LIMIT_REACHED.name()));
            }
            List<Duplicate> duplicates = errors.isEmpty() ? keys.match(v.guest()) : List.of();
            List<Warning> warnings = errors.isEmpty() ? households.check(v.guest()) : List.of();
            rows.add(new Row(r.rowNo(), errors.isEmpty() ? Status.VALID : Status.ERROR, r.values(),
                    List.copyOf(errors), duplicates, warnings));
        }
        return new ImportPreview(List.copyOf(rows));
    }

    public Counts counts() {
        int valid = (int) rows.stream().filter(r -> r.status() == Status.VALID).count();
        int duplicates = (int) rows.stream().filter(r -> !r.duplicates().isEmpty()).count();
        return new Counts(rows.size(), valid, rows.size() - valid, duplicates);
    }

    /**
     * D-74: per household (the normalized {@code household} value, as {@link ImportPlan} groups
     * rows), the first non-empty {@code household_email}, {@code household_phone} and
     * {@code plus_one_allowance} among the valid rows, and a warning on each later row that gives
     * a different one. Emails compare case-insensitively (as the GST-6 key does).
     */
    private static final class HouseholdValues {

        private record Kept(String value, String comparable, int rowNo) {
        }

        private final Map<String, Map<String, Kept>> byHousehold = new HashMap<>();

        List<Warning> check(ImportedGuest guest) {
            if (guest.household() == null) {
                return List.of();   // a solo guest (D-112): a household of its own, nothing to compare
            }
            Map<String, Kept> kept = byHousehold.computeIfAbsent(guest.household(), k -> new LinkedHashMap<>());
            List<Warning> warnings = new ArrayList<>();
            check(kept, "household_email", guest.householdEmail(), NormalizedKeys.email(guest.householdEmail()),
                    guest.rowNo(), warnings);
            check(kept, "household_phone", guest.householdPhone(), guest.householdPhone(), guest.rowNo(), warnings);
            String allowance = guest.plusOneAllowance() == null ? null : guest.plusOneAllowance().toString();
            check(kept, "plus_one_allowance", allowance, allowance, guest.rowNo(), warnings);
            return List.copyOf(warnings);
        }

        private static void check(Map<String, Kept> kept, String column, String value, String comparable, int rowNo,
                                  List<Warning> warnings) {
            if (value == null) {
                return;
            }
            Kept first = kept.putIfAbsent(column, new Kept(value, comparable, rowNo));
            if (first != null && !first.comparable().equals(comparable)) {
                warnings.add(new Warning(column, HOUSEHOLD_VALUE_CONFLICT, first.value(), first.rowNo()));
            }
        }
    }

    /** The GST-6 keys seen so far: the wedding's guests, then each valid row in file order. */
    private static final class Keys {

        private final Map<On, Map<String, UUID>> guests = new HashMap<>();
        private final Map<On, Map<String, Integer>> fileRows = new HashMap<>();

        Keys(List<ExistingGuest> existing) {
            for (On on : On.values()) {
                guests.put(on, new HashMap<>());
                fileRows.put(on, new HashMap<>());
            }
            for (ExistingGuest g : existing) {        // ascending id, so the oldest guest is the match
                put(guests.get(On.NAME), g.nameKey(), g.id());
                put(guests.get(On.EMAIL), g.emailKey(), g.id());
                put(guests.get(On.PHONE), g.phoneKey(), g.id());
            }
        }

        List<Duplicate> match(ImportedGuest guest) {
            Map<On, String> rowKeys = new LinkedHashMap<>();
            rowKeys.put(On.NAME, NormalizedKeys.name(guest.guest().firstName(), guest.guest().lastName()));
            rowKeys.put(On.EMAIL, NormalizedKeys.email(guest.guest().email()));
            rowKeys.put(On.PHONE, NormalizedKeys.phone(guest.guest().phone()));
            List<Duplicate> found = new ArrayList<>();
            rowKeys.forEach((on, key) -> {
                if (key == null) {
                    return;
                }
                UUID guestMatch = guests.get(on).get(key);
                if (guestMatch != null) {
                    found.add(new Duplicate(on, guestMatch, null));
                }
                Integer rowMatch = fileRows.get(on).get(key);
                if (rowMatch != null) {
                    found.add(new Duplicate(on, null, rowMatch));
                }
                fileRows.get(on).putIfAbsent(key, guest.rowNo());
            });
            return List.copyOf(found);
        }

        private static <V> void put(Map<String, V> map, String key, V value) {
            if (key != null) {
                map.putIfAbsent(key, value);
            }
        }
    }
}
