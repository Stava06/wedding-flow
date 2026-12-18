package com.weddingflow.guest.internal.importing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.weddingflow.guest.internal.domain.HouseholdFields;
import com.weddingflow.guest.internal.importing.ImportRowValidator.ImportedGuest;
import com.weddingflow.guest.internal.importing.ImportRowValidator.Validated;

/**
 * What a commit creates (API.md §B5): the preview's {@code VALID} rows minus the excluded ones,
 * re-validated from their stored values, grouped into one <b>new</b> household per distinct
 * {@code household} value in first-appearance order (imports never merge into existing
 * households, GST-6). A household's email, phone and plus-one allowance are the first non-empty
 * values among its rows, in file order.
 */
public record ImportPlan(List<PlannedHousehold> households, Set<String> tagNames, int rowsImported) {

    public record PlannedHousehold(HouseholdFields fields, List<ImportedGuest> guests) {
    }

    /** A stored {@code VALID} row no longer passes validation: the preview must be uploaded again. */
    public static final class Outdated extends RuntimeException {

        Outdated() {
            super("a stored VALID row no longer validates", null, false, false);
        }
    }

    public static ImportPlan of(ImportPreview preview, Set<Integer> excludedRows) {
        Map<String, List<ImportedGuest>> groups = new LinkedHashMap<>();
        Map<String, String> tagNames = new LinkedHashMap<>();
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
            groups.computeIfAbsent(v.guest().household(), k -> new ArrayList<>()).add(v.guest());
            v.guest().tags().forEach(t -> tagNames.putIfAbsent(ImportRowValidator.tagKey(t), t));
            imported++;
        }
        List<PlannedHousehold> households = new ArrayList<>(groups.size());
        groups.forEach((name, guests) -> households.add(new PlannedHousehold(fields(name, guests), List.copyOf(guests))));
        return new ImportPlan(List.copyOf(households), new LinkedHashSet<>(tagNames.values()), imported);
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
