package com.weddingflow.seating.internal.app;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSeating.Relations;
import com.weddingflow.guest.RelationCategory;

/**
 * D-116: a household's seating group for the group tables (D-96): the side + relation most of its
 * guests share (an owner-defined type is its own relation), whether most of its guests are family,
 * (of those with a relation set), and the closest closeness among those. A household's guests
 * usually agree; a plus-one without a relation set follows the others.
 *
 * @param key        "SIDE/RELATION" ("BRIDE/FAMILY", "GROOM/&lt;type id&gt;", "null/WORK"), or null
 * @param side       the side of {@code key}, or null
 * @param familyRank {@link Closeness#rank} of the closest family guest; MAX_VALUE when not family
 */
record HouseholdGroup(String key, String side, boolean family, int familyRank) {

    static HouseholdGroup of(List<Relations> members) {
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, String> sides = new TreeMap<>();
        int family = 0;
        int set = 0;
        int rank = Integer.MAX_VALUE;
        for (Relations r : members) {
            if (r.relation() == null) {
                continue;
            }
            set++;
            String relation = r.relationTypeId() != null ? r.relationTypeId().toString() : r.relation().name();
            String key = r.side() + "/" + relation;
            counts.merge(key, 1, Integer::sum);
            sides.put(key, r.side() == null ? null : r.side().name());
            if (r.relation() == RelationCategory.FAMILY) {
                family++;
                rank = Math.min(rank, Closeness.rank(r.closeness()));
            }
        }
        String key = counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        boolean isFamily = family * 2 > set;   // of the guests with a relation set
        return new HouseholdGroup(key, key == null ? null : sides.get(key), isFamily,
                isFamily ? rank : Integer.MAX_VALUE);
    }
}
