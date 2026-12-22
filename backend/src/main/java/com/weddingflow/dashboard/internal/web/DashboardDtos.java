package com.weddingflow.dashboard.internal.web;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.dashboard.internal.app.DashboardService.ActivityEntry;
import com.weddingflow.dashboard.internal.app.DashboardService.DashboardView;
import com.weddingflow.dashboard.internal.app.DashboardService.MealCount;
import com.weddingflow.guest.GuestQueries.GuestCounts;
import com.weddingflow.invitation.InvitationQueries.InvitationCounts;
import com.weddingflow.seating.SeatingQueries.SeatingProgress;
import com.weddingflow.shared.Page;

/** Response bodies of API.md §B8. */
final class DashboardDtos {

    private DashboardDtos() {
    }

    @Schema(name = "Dashboard", description = "Computed from the source tables on every call (DSH-6); never cached")
    record DashboardResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant generatedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) GuestTotals guests,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroupTotals attendingByAgeGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Every meal option in display order, retired ones included; attending guests only (DSH-2)")
            List<MealTotal> meals,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Attending guests who haven't chosen a meal") int attendingWithoutMeal,
            @Schema(requiredMode = RequiredMode.REQUIRED) HouseholdTotals households,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0", maximum = "1",
                    description = "households.responded ÷ households.invited (D-44); 0 with no household")
            double responseRate,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "date",
                    description = "The last day answers are accepted, in the wedding's zone") LocalDate rsvpDeadline,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, format = "int64",
                    description = "Days from today (wedding's zone) to the deadline; negative after it, null without one")
            Long daysUntilDeadline,
            @Schema(requiredMode = RequiredMode.REQUIRED) InvitationStateCounts invitations,
            @Schema(requiredMode = RequiredMode.REQUIRED) SeatingTotals seating) {

        static DashboardResponse of(DashboardView v) {
            GuestCounts g = v.guests();
            return new DashboardResponse(v.generatedAt(),
                    new GuestTotals(g.guests(), v.rsvp().attending(), v.rsvp().declined(), v.noAnswer()),
                    new AgeGroupTotals(g.attendingAdults(), g.attendingChildren(), g.attendingInfants()),
                    v.meals().stream().map(MealTotal::of).toList(), v.rsvp().attendingWithoutMeal(),
                    new HouseholdTotals(v.invitations().total(), v.invitations().householdsResponded()),
                    v.responseRate(), v.rsvpDeadline().orElse(null), v.daysUntilDeadline().orElse(null),
                    InvitationStateCounts.of(v.invitations()), SeatingTotals.of(v.seating()));
        }
    }

    @Schema(name = "DashboardGuestTotals", description = "DSH-1. invited = every guest of the wedding (INV-1)")
    record GuestTotals(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int invited,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int attending,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int declined,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int noAnswer) {
    }

    @Schema(name = "DashboardAgeGroupTotals", description = "DSH-1: attending guests by age group")
    record AgeGroupTotals(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int adult,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int child,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int infant) {
    }

    @Schema(name = "DashboardMealTotal")
    record MealTotal(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID mealOptionId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean retired,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int count) {

        static MealTotal of(MealCount m) {
            return new MealTotal(m.option().id(), m.option().name(), !m.option().active(), m.count());
        }
    }

    @Schema(name = "DashboardHouseholdTotals",
            description = "DSH-3, D-44: invited = every household (one invitation each, INV-1); responded = submitted at least once")
    record HouseholdTotals(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int invited,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int responded) {
    }

    @Schema(name = "InvitationStateCounts",
            description = "Invitations per display state (INV-3, J3); every state is present. The invitations list's filter-chip counts")
    record InvitationStateCounts(
            @JsonProperty("NOT_SENT") @Schema(name = "NOT_SENT", requiredMode = RequiredMode.REQUIRED, minimum = "0") int notSent,
            @JsonProperty("SENDING") @Schema(name = "SENDING", requiredMode = RequiredMode.REQUIRED, minimum = "0") int sending,
            @JsonProperty("SENT") @Schema(name = "SENT", requiredMode = RequiredMode.REQUIRED, minimum = "0") int sent,
            @JsonProperty("FAILED") @Schema(name = "FAILED", requiredMode = RequiredMode.REQUIRED, minimum = "0") int failed,
            @JsonProperty("OPENED") @Schema(name = "OPENED", requiredMode = RequiredMode.REQUIRED, minimum = "0") int opened,
            @JsonProperty("RESPONDED") @Schema(name = "RESPONDED", requiredMode = RequiredMode.REQUIRED, minimum = "0") int responded,
            @JsonProperty("REVOKED") @Schema(name = "REVOKED", requiredMode = RequiredMode.REQUIRED, minimum = "0") int revoked) {

        static InvitationStateCounts of(InvitationCounts c) {
            return new InvitationStateCounts(c.notSent(), c.sending(), c.sent(), c.failed(), c.opened(),
                    c.responded(), c.revoked());
        }
    }

    @Schema(name = "DashboardSeatingTotals", description = "DSH-4")
    record SeatingTotals(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int attendingSeated,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int attendingUnseated,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Seated guests who then declined (D-15)") int needsAttention,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Seat-taking assignments, flagged ones included (SEAT-5, D-19)") int seatsTaken,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int totalCapacity) {

        static SeatingTotals of(SeatingProgress p) {
            return new SeatingTotals(p.attendingSeated(), p.attendingUnseated(), p.needsAttention(), p.seatsTaken(),
                    p.totalCapacity());
        }
    }

    @Schema(name = "ActivityItem", description = "DSH-5: one accepted RSVP submission (RSVP-9) of any household")
    record ActivityItem(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID submissionId,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The household's invitation; its history (listRsvpSubmissions) has the details")
            UUID invitationId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "The household's name; null only if the household is gone") String householdName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the person whose personal link answered; null = the household link")
            UUID personalGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "That person's name; null for the household link or an erased person (PRV-3)")
            String personName,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant submittedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"object", "null"},
                    description = "What changed; null once the entry was scrubbed (erasure, anonymization, PRV-3)")
            ActivityChanges changes) {

        static ActivityItem of(ActivityEntry e) {
            return new ActivityItem(e.submissionId(), e.invitationId(), e.householdId(), e.householdName().orElse(null),
                    e.personalGuestId().orElse(null), e.personName().orElse(null), e.submittedAt(),
                    e.summary().map(c -> new ActivityChanges(c.nowAttending(), c.nowDeclined(), c.plusOnesAdded(),
                            c.plusOnesRemoved(), c.mealChanges())).orElse(null));
        }
    }

    @Schema(name = "ActivityChanges",
            description = "Counts over one submission's diff; all zero when nothing visible changed (a no-op save or a "
                    + "dietary-notes-only edit look the same, D-67)")
    record ActivityChanges(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Guests whose answer became attending (a first answer included)") int attending,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Guests whose answer became declined") int declined,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int plusOnesAdded,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0") int plusOnesRemoved,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0",
                    description = "Guests whose meal choice was set or changed") int mealChanges) {
    }

    @Schema(name = "PageActivityItem")
    record ActivityPage(@Schema(requiredMode = RequiredMode.REQUIRED) List<ActivityItem> items,
                        @Schema(requiredMode = RequiredMode.REQUIRED) int page,
                        @Schema(requiredMode = RequiredMode.REQUIRED) int size,
                        @Schema(requiredMode = RequiredMode.REQUIRED) long totalItems) {

        static ActivityPage of(Page<ActivityEntry> page) {
            return new ActivityPage(page.items().stream().map(ActivityItem::of).toList(), page.page(), page.size(),
                    page.totalItems());
        }
    }
}
