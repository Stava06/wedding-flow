package com.weddingflow.guest.internal.app;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestFacetProvider;
import com.weddingflow.guest.GuestFacetProvider.Facet;
import com.weddingflow.guest.GuestFacetProvider.FacetBadge;
import com.weddingflow.guest.GuestFacetProvider.FacetMatch;
import com.weddingflow.guest.internal.app.Views.GuestListItemView;
import com.weddingflow.guest.internal.domain.FacetSelection;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestFilter;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRef;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * {@code listGuests} and {@code searchGuests} (GST-3, API.md §B4, LLD §3.3). The facet filters
 * ({@code rsvpStatus}, {@code seating}) become one {@link FacetSelection} from the providers' id
 * sets, applied in SQL before {@code LIMIT}. Without a provider (before slices 7.5 and 7.8) every
 * guest is {@code NO_ANSWER} and {@code UNSEATED}.
 */
@Service
public class GuestListService {

    static final String NO_ANSWER = "NO_ANSWER";
    static final String UNSEATED = "UNSEATED";

    private final WeddingAccess access;
    private final GuestSql sql;
    private final ObjectProvider<GuestFacetProvider> providers;

    GuestListService(WeddingAccess access, GuestSql sql, ObjectProvider<GuestFacetProvider> providers) {
        this.access = access;
        this.sql = sql;
        this.providers = providers;
    }

    @Transactional(readOnly = true)
    public Page<GuestListItemView> list(WeddingId wedding, GuestListQuery query) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        Optional<GuestFacetProvider> rsvp = provider(Facet.RSVP_STATUS);
        Optional<GuestFacetProvider> seating = provider(Facet.SEATING);
        Optional<GuestFacetProvider> meal = provider(Facet.MEAL);
        FacetSelection selection = facet(wedding, rsvp, query.rsvpStatuses(), NO_ANSWER)
                .and(facet(wedding, seating, query.seatings(), UNSEATED))
                .and(facet(wedding, meal, query.mealOptionIds().stream().map(UUID::toString)
                        .collect(Collectors.toSet()), null));
        GuestFilter filter = new GuestFilter(query.householdIds(), query.tagIds(), query.ageGroups(), query.origins(),
                query.term().map(t -> t.key()).orElse(""), selection.include(),
                selection.include() ? selection.ids() : Set.of(), selection.include() ? Set.of() : selection.ids(),
                query.sides(), query.relations(), query.relationTypeIds());
        List<GuestRow> rows = sql.guests(wedding.value(), filter, query.sort(), query.page().size(),
                query.page().offset());
        long total = sql.countGuests(wedding.value(), filter);
        Set<UUID> pageIds = rows.stream().map(GuestRow::id).collect(Collectors.toSet());
        Map<UUID, List<TagRef>> tags = sql.tagsOf(wedding.value(), pageIds);
        Map<GuestId, FacetBadge> rsvpBadges = badges(wedding, rsvp, pageIds);
        Map<GuestId, FacetBadge> seatBadges = badges(wedding, seating, pageIds);
        Map<UUID, Integer> memberCounts = sql.memberCounts(wedding.value(),
                rows.stream().map(GuestRow::householdId).collect(Collectors.toSet()));
        List<GuestListItemView> items = rows.stream().map(row -> {
            GuestId id = GuestId.of(row.id());
            Optional<FacetBadge> answer = Optional.ofNullable(rsvpBadges.get(id));
            Optional<FacetBadge> seat = Optional.ofNullable(seatBadges.get(id));
            return new GuestListItemView(row, tags.getOrDefault(row.id(), List.of()),
                    answer.map(FacetBadge::value).orElse(NO_ANSWER), seat.map(FacetBadge::value).orElse(UNSEATED),
                    answer.flatMap(FacetBadge::refId), seat.flatMap(FacetBadge::refId),
                    seat.flatMap(FacetBadge::refName), seat.flatMap(FacetBadge::refNumber),
                    memberCounts.getOrDefault(row.householdId(), 0));
        }).toList();
        return new Page<>(items, query.page().page(), query.page().size(), total);
    }

    private Optional<GuestFacetProvider> provider(Facet facet) {
        return providers.orderedStream().filter(p -> p.facet() == facet).findFirst();
    }

    /**
     * OR over the requested values; with no provider only the default value matches (everyone),
     * and for a facet without a default ({@code MEAL}) nobody does.
     */
    private static FacetSelection facet(WeddingId wedding, Optional<GuestFacetProvider> provider, Set<String> values,
                                        String defaultValue) {
        return FacetSelection.anyOf(values.stream().sorted().map(value -> {
            if (provider.isEmpty()) {
                return value.equals(defaultValue) ? FacetSelection.ALL : FacetSelection.NONE;   // null-safe
            }
            return switch (provider.get().match(wedding, value)) {
                case FacetMatch.Include include -> FacetSelection.only(ids(include.ids()));
                case FacetMatch.Exclude exclude -> FacetSelection.allExcept(ids(exclude.ids()));
            };
        }).toList());
    }

    private static Map<GuestId, FacetBadge> badges(WeddingId wedding, Optional<GuestFacetProvider> provider,
                                                   Set<UUID> pageIds) {
        if (provider.isEmpty() || pageIds.isEmpty()) {
            return Map.of();
        }
        return provider.get().badges(wedding, pageIds.stream().map(GuestId::of).collect(Collectors.toSet()));
    }

    private static Set<UUID> ids(Set<GuestId> ids) {
        return ids.stream().map(GuestId::value).collect(Collectors.toSet());
    }
}
