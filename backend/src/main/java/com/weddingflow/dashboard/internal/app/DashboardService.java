package com.weddingflow.dashboard.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.GuestCounts;
import com.weddingflow.invitation.InvitationQueries;
import com.weddingflow.invitation.InvitationQueries.InvitationCounts;
import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.invitation.RsvpQueries.ActivitySummary;
import com.weddingflow.invitation.RsvpQueries.RsvpActivity;
import com.weddingflow.invitation.RsvpQueries.RsvpTotals;
import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.SeatingQueries.SeatingProgress;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingQueries;

/**
 * {@code getDashboard} (DSH-1…4, DSH-6; API.md §B8, LLD §3.8). {@code VIEWER}+ with {@code READ}
 * intent, so it works on every status. Every number is an SQL aggregate over the source tables,
 * computed by the owning module behind its query API (no copy, no cache: DSH-6, API.md §A13).
 *
 * <p>The transaction is read-only and {@code REPEATABLE READ}, so the six aggregates come from one
 * snapshot and agree with each other (for example attending + declined ≤ invited) even while
 * RSVPs arrive. It takes no locks and writes nothing, so it can't fail with a serialization error
 * (CONCURRENCY §1's reasons for READ COMMITTED concern lock-then-read writers, not this).
 */
@Service
public class DashboardService {

    private final WeddingAccess access;
    private final WeddingQueries weddings;
    private final GuestQueries guests;
    private final InvitationQueries invitations;
    private final RsvpQueries rsvp;
    private final SeatingQueries seating;
    private final Clock clock;

    DashboardService(WeddingAccess access, WeddingQueries weddings, GuestQueries guests,
                     InvitationQueries invitations, RsvpQueries rsvp, SeatingQueries seating, Clock clock) {
        this.access = access;
        this.weddings = weddings;
        this.guests = guests;
        this.invitations = invitations;
        this.rsvp = rsvp;
        this.seating = seating;
        this.clock = clock;
    }

    /** One meal option with its attending guests (retired options included, DSH-2). */
    public record MealCount(WeddingQueries.MealOptionRef option, int count) {
    }

    /**
     * The composed figures. {@code daysUntilDeadline} counts days in the wedding's zone and is
     * negative after the deadline; both are empty without a deadline.
     */
    public record DashboardView(Instant generatedAt, GuestCounts guests, RsvpTotals rsvp, List<MealCount> meals,
                                InvitationCounts invitations, SeatingProgress seating,
                                Optional<LocalDate> rsvpDeadline, Optional<Long> daysUntilDeadline) {

        public int noAnswer() {
            return Math.max(0, guests.guests() - rsvp.attending() - rsvp.declined());
        }

        /** D-44: households that submitted at least once ÷ households invited; 0 with no household. */
        public double responseRate() {
            int invited = invitations.total();
            return invited == 0 ? 0 : (double) invitations.householdsResponded() / invited;
        }
    }

    /**
     * One DSH-5 activity entry: who answered (the household, and for a personal link the person,
     * D-106) and the counts of what changed. {@code householdName} is empty only if the household
     * is gone; {@code personName} is empty for the household link and for an erased person (PRV-3).
     */
    public record ActivityEntry(UUID submissionId, UUID invitationId, UUID householdId, Optional<String> householdName,
                                Optional<UUID> personalGuestId, Optional<String> personName, Instant submittedAt,
                                Optional<ActivitySummary> summary) {
    }

    /**
     * {@code getDashboardActivity} (DSH-5): the wedding's RSVP submissions, newest first, with the
     * names resolved through the guest module's query API. {@code VIEWER}+ with {@code READ}
     * intent: the entries carry no dietary notes (D-57, D-67), meal ids or plus-one names, only
     * counts. One {@code REPEATABLE READ} snapshot, so the page and its total agree.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<ActivityEntry> activity(WeddingId wedding, int page, int size) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<RsvpActivity> items = rsvp.recentActivity(wedding, size, (long) page * size);
        long total = rsvp.activityCount(wedding);
        Set<HouseholdId> households = items.stream().map(RsvpActivity::householdId).collect(Collectors.toSet());
        Map<HouseholdId, String> names = guests.contactsOf(wedding, households).values().stream()
                .collect(Collectors.toMap(GuestQueries.HouseholdContact::id, GuestQueries.HouseholdContact::displayName));
        Set<HouseholdId> personal = items.stream().filter(a -> a.personalGuestId().isPresent())
                .map(RsvpActivity::householdId).collect(Collectors.toSet());
        Map<GuestId, GuestQueries.Member> people = personal.isEmpty() ? Map.of()
                : guests.members(wedding, personal).stream()
                        .collect(Collectors.toMap(GuestQueries.Member::id, Function.identity()));
        List<ActivityEntry> entries = items.stream()
                .map(a -> new ActivityEntry(a.submissionId(), a.invitationId(), a.householdId().value(),
                        Optional.ofNullable(names.get(a.householdId())),
                        a.personalGuestId().map(GuestId::value),
                        a.personalGuestId().map(people::get).filter(m -> !m.erased())
                                .map(GuestQueries.Member::fullName),
                        a.submittedAt(), a.summary()))
                .toList();
        return new Page<>(entries, page, size, total);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DashboardView dashboard(WeddingId wedding) {
        WeddingContext ctx = access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        Instant now = clock.instant();
        RsvpTotals totals = rsvp.totals(wedding);
        Set<GuestId> attending = rsvp.attendingGuestIds(wedding);
        GuestCounts guestCounts = guests.guestCounts(wedding, attending);
        SeatingProgress progress = seating.progress(wedding, attending);
        InvitationCounts invitationCounts = invitations.counts(wedding);
        List<MealCount> meals = weddings.mealOptions(wedding).stream()
                .map(o -> new MealCount(o, totals.attendingByMeal().getOrDefault(o.id(), 0)))
                .toList();
        Optional<LocalDate> deadline = weddings.publicDetails(wedding).flatMap(PublicWeddingDetails::rsvpDeadline);
        LocalDate today = LocalDate.ofInstant(now, ctx.zone());
        return new DashboardView(now, guestCounts, totals, meals, invitationCounts, progress, deadline,
                deadline.map(d -> ChronoUnit.DAYS.between(today, d)));
    }
}
