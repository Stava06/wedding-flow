package com.weddingflow.seating.internal.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Automatic table names (D-97, SEAT-13): a table without a custom name is called after the groups
 * seated there, and the name follows the guests as they move. Computed when the table is read, so
 * no assignment ever writes the table row (no L6 for moves away, no version bumps on renames).
 *
 * <p>A group is a household (its display name), except that at a table created from a tag (D-96)
 * the guests carrying that tag form one group, called after the tag ("School friends", or
 * "School friends 2" when the tag's guests were split over several tables). Groups are ordered
 * the tag's group first, then by guests seated (most first), then by name and id. One group:
 * "Cohen"; two: "Cohen &amp; Levi"; more: "Cohen, Levi +2". An empty table is called after its
 * tag group if it has one, otherwise it is numbered only ({@link Source#NUMBER}, "Table 7"; the
 * SPA localizes it from {@code number}).
 */
public final class TableNames {

    /** How the name came about; the SPA localizes {@link #NUMBER} and may re-join {@link #GROUPS}. */
    public enum Source { CUSTOM, GROUPS, NUMBER }

    /** A guest at the table, as the namer needs it: no personal names, only the household's. */
    public record Seated(UUID guestId, UUID householdId, String householdName, Set<UUID> tagIds) {
    }

    /** {@code groups}: every group label in display order (empty for {@link Source#CUSTOM} and {@link Source#NUMBER}). */
    public record Name(String display, Source source, List<String> groups) {

        public Name {
            groups = List.copyOf(groups);
        }
    }

    /** The tag a table was created from, with its current name (null when the tag is gone). */
    public record Seed(UUID tagId, String tagName, Integer index) {

        String label() {
            return index == null ? tagName : tagName + " " + index;
        }
    }

    static final int SHOWN = 2;

    private TableNames() {
    }

    public static Name of(String customName, int number, Seed seed, List<Seated> seated) {
        if (customName != null) {
            return new Name(customName, Source.CUSTOM, List.of());
        }
        boolean hasSeed = seed != null && seed.tagName() != null;
        int seedCount = 0;
        Map<UUID, Group> households = new LinkedHashMap<>();
        for (Seated guest : seated) {
            if (hasSeed && guest.tagIds().contains(seed.tagId())) {
                seedCount++;
            } else {
                households.computeIfAbsent(guest.householdId(), id -> new Group(id, guest.householdName())).count++;
            }
        }
        List<String> groups = new ArrayList<>();
        if (hasSeed && (seedCount > 0 || seated.isEmpty())) {
            groups.add(seed.label());
        }
        households.values().stream()
                .sorted(Comparator.comparingInt((Group g) -> -g.count)
                        .thenComparing(g -> g.name.toLowerCase(Locale.ROOT))
                        .thenComparing(g -> g.id))
                .forEach(g -> groups.add(g.name));
        if (groups.isEmpty()) {
            return new Name("Table " + number, Source.NUMBER, List.of());
        }
        return new Name(join(groups), Source.GROUPS, groups);
    }

    /**
     * The one-line label of a table outside the map (D-98: "they need to know which table seats on
     * the map"): the CSV export and other plain-text uses show "Table 12 · Cohen &amp; Levi"; a table
     * named by its number only is just "Table 12". The SPA builds its own localized form from
     * {@code number} and the name.
     */
    public static String chartLabel(int number, Name name) {
        return name.source() == Source.NUMBER ? name.display() : "Table " + number + " · " + name.display();
    }

    /** "A", "A &amp; B", "A, B +N". */
    static String join(List<String> groups) {
        return switch (groups.size()) {
            case 1 -> groups.getFirst();
            case 2 -> groups.get(0) + " & " + groups.get(1);
            default -> groups.get(0) + ", " + groups.get(1) + " +" + (groups.size() - SHOWN);
        };
    }

    private static final class Group {
        final UUID id;
        final String name;
        int count;

        Group(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
