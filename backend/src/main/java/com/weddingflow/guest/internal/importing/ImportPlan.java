package com.weddingflow.guest.internal.importing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.domain.HouseholdFields;
import com.weddingflow.guest.internal.importing.ImportRowValidator.ImportedGuest;
import com.weddingflow.guest.internal.importing.ImportRowValidator.Validated;

/**
 * What a commit creates (API.md §B5): the preview's {@code VALID} rows minus the excluded ones,
 * re-validated from their stored values, grouped into one <b>new</b> household per distinct
 * {@code household} value in first-appearance order (imports never merge into existing
 * households, GST-6). A household's email, phone and plus-one allowance are the first non-empty
 * values among its rows, in file order. D-112: a row without a {@code household} value is a solo
 * guest: a household of its own named after the guest ({@link HouseholdFields#nameFor}), whose
 * contact email and phone fall back to the guest's own.
 */
public record ImportPlan(List<PlannedHousehold> households, Set<String> tagNames, int rowsImported,
                         Set<String> relationTypeNames) {

    public record PlannedHousehold(HouseholdFields fields, List<ImportedGuest> guests) {
    }

    /** A stored {@code VALID} row no longer passes validation: the preview must be uploaded again. */
    public static final class Outdated extends RuntimeException {

        Outdated() {
            super("a stored VALID row no longer validates", null, false, false);
        }
    }

    public static ImportPlan of(ImportPreview preview, Set<Integer> excludedRows) {
        // Keyed by the household value, or by the row for a solo guest (never equal to a value).
        Map<Object, List<ImportedGuest>> groups = new LinkedHashMap<>();
        Map<String, String> tagNames = new LinkedHashMap<>();
        Map<String, String> typeNames = new LinkedHashMap<>();
        int imported = 0;
        for (ImportPreview.Row row : preview.rows()) {
            if (row.status() != ImportPreview.Status.VALID || excludedRows.contains(row.rowNo())) {
                continue;
            }
            Validated v = ImportRowValidator.validate(row.raw());
            if (!v.valid()) {
                // Only if the validation rules changed since the upload (a deploy within the 24 h).
                throw new Outdated();
            }
            Object key = v.guest().household() == null ? Integer.valueOf(row.rowNo()) : v.guest().household();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(v.guest());
            v.guest().tags().forEach(t -> tagNames.putIfAbsent(ImportRowValidator.tagKey(t), t));
            if (v.guest().relationTypeName() != null) {                                        // D-116
                typeNames.putIfAbsent(ImportRowValidator.tagKey(v.guest().relationTypeName()),
                        v.guest().relationTypeName());
            }
            imported++;
        }
        List<PlannedHousehold> households = new ArrayList<>(groups.size());
        groups.forEach((key, guests) -> households.add(new PlannedHousehold(
                key instanceof String name ? fields(name, guests) : solo(guests.getFirst()), List.copyOf(guests))));
        return new ImportPlan(List.copyOf(households), new LinkedHashSet<>(tagNames.values()), imported,
                new LinkedHashSet<>(typeNames.values()));
    }

    private static HouseholdFields solo(ImportedGuest guest) {
        GuestFields person = guest.guest();
        return new HouseholdFields(HouseholdFields.nameFor(person.firstName(), person.lastName()),
                guest.householdEmail() != null ? guest.householdEmail() : person.email(),
                guest.householdPhone() != null ? guest.householdPhone() : person.phone(),
                guest.plusOneAllowance() == null ? 0 : guest.plusOneAllowance(), null);
    }

    private static HouseholdFields fields(String name, List<ImportedGuest> guests) {
        String email = null;
        String phone = null;
        Integer allowance = null;
        for (ImportedGuest g : guests) {
            email = email != null ? email : g.householdEmail();
            phone = phone != null ? phone : g.householdPhone();
            allowance = allowance != null ? allowance : g.plusOneAllowance();
        }
        return new HouseholdFields(name, email, phone, allowance == null ? 0 : allowance, null);
    }
}
