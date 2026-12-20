package com.weddingflow.invitation.internal.app;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestAnswerProvider;
import com.weddingflow.guest.GuestFacetProvider;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * The guest module's SPIs filled from the stored answers (LLD §3.3/§3.4, UX gap G-1): the RSVP
 * answers of a household's members ({@link GuestAnswerProvider}, notes only for {@code EDITOR}+,
 * D-57) and the guest list's {@code RSVP_STATUS} and {@code MEAL} facets. All join the caller's
 * read transaction.
 */
@Configuration(proxyBeanMethods = false)
class RsvpGuestProviders {

    static final String ATTENDING = "ATTENDING";
    static final String DECLINED = "DECLINED";
    static final String NO_ANSWER = "NO_ANSWER";

    @Bean
    GuestAnswerProvider rsvpAnswers(RsvpSql sql) {
        return new Answers(sql);
    }

    @Bean
    GuestFacetProvider rsvpStatusFacet(RsvpSql sql) {
        return new StatusFacet(sql);
    }

    @Bean
    GuestFacetProvider mealFacet(RsvpSql sql) {
        return new MealFacet(sql);
    }

    static class Answers implements GuestAnswerProvider {

        private final RsvpSql sql;

        Answers(RsvpSql sql) {
            this.sql = sql;
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
        public Map<GuestId, GuestAnswer> answers(WeddingId wedding, Set<GuestId> guests, boolean includeDietaryNotes) {
            if (guests.isEmpty()) {
                return Map.of();
            }
            Map<GuestId, GuestAnswer> answers = new HashMap<>();
            sql.responses(wedding.value(), guests.stream().map(GuestId::value).toList(), includeDietaryNotes)
                    .forEach(r -> answers.put(GuestId.of(r.guestId()), new GuestAnswer(r.attending(),
                            Optional.ofNullable(r.mealOptionId()), Optional.ofNullable(r.dietaryNotes()),
                            r.answeredAt())));
            return answers;
        }
    }

    static class StatusFacet implements GuestFacetProvider {

        private final RsvpSql sql;

        StatusFacet(RsvpSql sql) {
            this.sql = sql;
        }

        @Override
        public Facet facet() {
            return Facet.RSVP_STATUS;
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
        public FacetMatch match(WeddingId wedding, String value) {
            return switch (value) {
                case ATTENDING -> new FacetMatch.Include(ids(sql.guestsAnswered(wedding.value(), true)));
                case DECLINED -> new FacetMatch.Include(ids(sql.guestsAnswered(wedding.value(), false)));
                case NO_ANSWER -> new FacetMatch.Exclude(ids(sql.guestsAnswered(wedding.value())));
                default -> new FacetMatch.Include(Set.of());
            };
        }

        /** The answer's status, with its meal option as the reference (G-1). No notes. */
        @Override
        @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
        public Map<GuestId, FacetBadge> badges(WeddingId wedding, Set<GuestId> pageIds) {
            Map<GuestId, FacetBadge> badges = new HashMap<>();
            sql.responses(wedding.value(), pageIds.stream().map(GuestId::value).toList(), false)
                    .forEach(r -> badges.put(GuestId.of(r.guestId()), new FacetBadge(r.attending() ? ATTENDING : DECLINED,
                            Optional.ofNullable(r.mealOptionId()), Optional.empty())));
            return badges;
        }
    }

    static class MealFacet implements GuestFacetProvider {

        private final RsvpSql sql;

        MealFacet(RsvpSql sql) {
            this.sql = sql;
        }

        @Override
        public Facet facet() {
            return Facet.MEAL;
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
        public FacetMatch match(WeddingId wedding, String value) {
            UUID meal;
            try {
                meal = UUID.fromString(value);
            } catch (IllegalArgumentException e) {
                return new FacetMatch.Include(Set.of());
            }
            return new FacetMatch.Include(ids(sql.guestsWithMeal(wedding.value(), meal)));
        }

        @Override
        public Map<GuestId, FacetBadge> badges(WeddingId wedding, Set<GuestId> pageIds) {
            return Map.of();
        }
    }

    private static Set<GuestId> ids(java.util.List<UUID> ids) {
        return ids.stream().map(GuestId::of).collect(Collectors.toSet());
    }
}
