package com.weddingflow.seating.internal.ai;

import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The AI's free text (table notes, unplaced notes, the summary) as stored: each guest, household
 * and table alias the AI wrote is replaced by a reference to the real id ({@code ⟦G:id⟧},
 * {@code ⟦H:id⟧}, {@code ⟦T:id⟧}), never by a name. Only the response to the couple resolves the
 * references to the guest's name, the household's name and the table's current number
 * ({@link #resolve}), so the stored draft holds no names and the AI never sees one (D-102), while
 * the couple reads "Dana Levi and the Cohen family sit at Table 4" instead of "a guest and a
 * household sit at a table" (owner, 2026-12-22: the notes were unreadable).
 */
public final class NoteText {

    /** One reference: the kind (G, H, T) and the id. */
    private static final Pattern REFERENCE = Pattern.compile("⟦([GHT]):([0-9a-f-]{36})⟧");
    /** The reference brackets never come from the AI's own text. */
    static final Pattern BRACKETS = Pattern.compile("[⟦⟧]");

    public enum Kind { GUEST, HOUSEHOLD, TABLE }

    private NoteText() {
    }

    /** The ids of one kind referenced in {@code stored}. */
    public static java.util.Set<UUID> ids(String stored, Kind kind) {
        java.util.Set<UUID> out = new java.util.LinkedHashSet<>();
        if (stored == null) {
            return out;
        }
        Matcher m = REFERENCE.matcher(stored);
        while (m.find()) {
            if (m.group(1).charAt(0) == kind.name().charAt(0)) {
                out.add(UUID.fromString(m.group(2)));
            }
        }
        return out;
    }

    static String reference(Kind kind, UUID id) {
        return "⟦" + kind.name().charAt(0) + ":" + id + "⟧";
    }

    /**
     * The text for the couple, each reference replaced by {@code names} (null when it no longer
     * resolves: the guest was deleted, say; then a generic word), cut to {@code max} characters.
     */
    public static String resolve(String stored, Function<Kind, Function<UUID, String>> names, int max) {
        if (stored == null) {
            return null;
        }
        Matcher m = REFERENCE.matcher(stored);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            Kind kind = switch (m.group(1)) {
                case "G" -> Kind.GUEST;
                case "H" -> Kind.HOUSEHOLD;
                default -> Kind.TABLE;
            };
            String name = names.apply(kind).apply(UUID.fromString(m.group(2)));
            if (name == null) {
                name = switch (kind) {
                    case GUEST -> "a guest";
                    case HOUSEHOLD -> "a household";
                    case TABLE -> "a table";
                };
            }
            m.appendReplacement(out, Matcher.quoteReplacement(name));
        }
        m.appendTail(out);
        String text = out.toString();
        return text.length() <= max ? text : text.substring(0, max - 1).strip() + "…";
    }
}
