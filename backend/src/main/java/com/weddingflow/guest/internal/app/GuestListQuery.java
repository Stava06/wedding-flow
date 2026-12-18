package com.weddingflow.guest.internal.app;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.internal.domain.SearchTerm;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestSort;

/**
 * The filters of {@code listGuests} / {@code searchGuests} (API.md §B4). Repeated values of one
 * parameter mean "any of"; different parameters combine with AND (§A3). Empty = no filter.
 * {@code rsvpStatuses}, {@code seatings} and {@code mealOptionIds} are facet values answered by
 * {@code GuestFacetProvider}s.
 */
public record GuestListQuery(Set<UUID> householdIds, Set<UUID> tagIds, Set<AgeGroup> ageGroups,
                             Set<GuestOrigin> origins, Set<String> rsvpStatuses, Set<String> seatings,
                             Set<UUID> mealOptionIds,
                             Optional<SearchTerm> term, GuestSort sort, PageRequest page) {

    public GuestListQuery {
        householdIds = Set.copyOf(householdIds);
        tagIds = Set.copyOf(tagIds);
        ageGroups = Set.copyOf(ageGroups);
        origins = Set.copyOf(origins);
        rsvpStatuses = Set.copyOf(rsvpStatuses);
        seatings = Set.copyOf(seatings);
        mealOptionIds = Set.copyOf(mealOptionIds);
    }
}
