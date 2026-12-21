package com.weddingflow.guest.internal.importing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.domain.Fields;
import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.importing.ImportCsv.RawRow;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/**
 * Validates one CSV row with the same rules as the JSON API (API.md §A4, §B4, §B5; PROBLEM_TYPES
 * §5), reporting each problem as {@code {column, code}} with the template column name. A row is
 * imported only when it has no error.
 */
public final class ImportRowValidator {

    private ImportRowValidator() {
    }

    public record CellError(String column, String code) {
    }

    /**
     * A valid row: the household it names ({@code null} for a solo guest, D-112), the household
     * fields it carries, and the guest.
     */
    public record ImportedGuest(int rowNo, String household, String householdEmail, String householdPhone,
                                Integer plusOneAllowance, GuestFields guest, List<String> tags, GuestSide side,
                                RelationCategory relation, String relationTypeName, Closeness closeness) {

        public ImportedGuest(int rowNo, String household, String householdEmail, String householdPhone,
                             Integer plusOneAllowance, GuestFields guest, List<String> tags) {
            this(rowNo, household, householdEmail, householdPhone, plusOneAllowance, guest, tags, null, null, null,
                    null);
        }
    }

    /** Exactly one of {@code guest} (valid) or a non-empty {@code errors} (invalid). */
    public record Validated(int rowNo, List<CellError> errors, ImportedGuest guest) {

        public boolean valid() {
            return errors.isEmpty();
        }
    }

    public static Validated validate(RawRow row) {
        FieldErrors errors = new FieldErrors();
        // D-112: an empty household makes the row a solo guest, in a household of its own.
        String household = Fields.optional(row.get("household"), "household", Fields.HOUSEHOLD_NAME_MAX, false,
                errors);
        String householdEmail = Fields.email(row.get("household_email"), "household_email", errors);
        String householdPhone = Fields.phone(row.get("household_phone"), "household_phone", errors);
        Integer allowance = allowance(row.get("plus_one_allowance"), errors);

        String firstName = Fields.required(row.get("first_name"), "first_name", Fields.NAME_MAX, errors);
        String lastName = Fields.optional(row.get("last_name"), "last_name", Fields.NAME_MAX, false, errors);
        AgeGroup ageGroup = ageGroup(row.get("age_group"), errors);
        Boolean needsSeatRaw = bool(row.get("needs_seat"), errors);
        boolean needsSeat = Fields.needsSeat(ageGroup, needsSeatRaw, "needs_seat", errors);
        String email = Fields.email(row.get("email"), "email", errors);
        String phone = Fields.phone(row.get("phone"), "phone", errors);
        String notes = Fields.optional(row.get("notes"), "notes", Fields.NOTES_MAX, true, errors);
        List<String> tags = tags(row.get("tags"), errors);
        // D-116: side and closeness are codes; relation is a built-in code or a relation type's name.
        GuestSide side = code(GuestSide.class, row.get("side"), "side", errors);
        Closeness closeness = code(Closeness.class, row.get("closeness"), "closeness", errors);
        String relationRaw = row.get("relation") == null ? null : row.get("relation").strip();
        RelationCategory relation = null;
        String relationTypeName = null;
        if (relationRaw != null && !relationRaw.isEmpty()) {
            relation = builtIn(relationRaw);
            if (relation == null) {
                relationTypeName = Fields.tagName(relationRaw, "relation", errors);
            }
        }

        if (!errors.isEmpty()) {
            return new Validated(row.rowNo(), cellErrors(errors), null);
        }
        GuestFields guest = new GuestFields(firstName, lastName, ageGroup, needsSeat, email, phone, notes);
        return new Validated(row.rowNo(), List.of(), new ImportedGuest(row.rowNo(), household, householdEmail,
                householdPhone, allowance, guest, tags, side, relation, relationTypeName, closeness));
    }

    private static <E extends Enum<E>> E code(Class<E> type, String raw, String column, FieldErrors errors) {
        String value = raw == null ? null : raw.strip();
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            errors.add(column, FieldErrorCode.UNKNOWN_VALUE);
            return null;
        }
    }

    /** A built-in relation code, case-insensitively; {@code null} for anything else (a relation type's name). */
    public static RelationCategory builtIn(String value) {
        for (RelationCategory c : RelationCategory.values()) {
            if (c.name().equals(value.strip().toUpperCase(Locale.ROOT))) {
                return c;
            }
        }
        return null;
    }

    private static Integer allowance(String raw, FieldErrors errors) {
        String value = raw == null ? null : raw.strip();
        if (value == null || value.isEmpty()) {
            return null;
        }
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            errors.add("plus_one_allowance", FieldErrorCode.INVALID_FORMAT);
            return null;
        }
        return Fields.allowance(parsed, "plus_one_allowance", errors);
    }

    private static AgeGroup ageGroup(String raw, FieldErrors errors) {
        String value = raw == null ? null : raw.strip();
        if (value == null || value.isEmpty()) {
            return AgeGroup.ADULT;
        }
        try {
            return AgeGroup.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            errors.add("age_group", FieldErrorCode.UNKNOWN_VALUE);
            return AgeGroup.ADULT;
        }
    }

    private static Boolean bool(String raw, FieldErrors errors) {
        String value = raw == null ? null : raw.strip();
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (value.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        errors.add("needs_seat", FieldErrorCode.INVALID_FORMAT);
        return null;
    }

    /**
     * {@code ;}-separated, blanks dropped, de-duplicated case-insensitively (the first spelling
     * wins). Each name follows the tag-name rules of {@code createTag} ({@link Fields#tagName}: at
     * most 50 characters, no control characters, no {@code ;}, D-73); splitting on {@code ;}
     * already guarantees the last.
     */
    static List<String> tags(String raw, FieldErrors errors) {
        if (raw == null) {
            return List.of();
        }
        Map<String, String> byKey = new LinkedHashMap<>();
        for (String part : raw.split(String.valueOf(Fields.TAG_SEPARATOR), -1)) {
            FieldErrors partErrors = new FieldErrors();
            if (part.isBlank()) {
                continue;
            }
            String name = Fields.tagName(part, "tags", partErrors);
            if (!partErrors.isEmpty()) {
                partErrors.items().forEach(item -> errors.add("tags", FieldErrorCode.valueOf((String) item.get("code"))));
                continue;
            }
            if (name != null) {
                byKey.putIfAbsent(tagKey(name), name);
            }
        }
        return List.copyOf(byKey.values());
    }

    /** Tag names are unique per wedding case-insensitively ({@code uq_tag_name} on {@code lower(name)}). */
    public static String tagKey(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static List<CellError> cellErrors(FieldErrors errors) {
        Set<CellError> unique = new LinkedHashSet<>();
        errors.items().forEach(item -> unique.add(new CellError((String) item.get("pointer"), (String) item.get("code"))));
        return new ArrayList<>(unique);
    }
}
