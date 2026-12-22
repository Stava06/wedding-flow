package com.weddingflow.invitation.internal.app;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.invitation.InvitationQueries;
import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * {@link InvitationQueries} and {@link RsvpQueries} (LLD §3.4): seating's attendance reads, the
 * dashboard's aggregates (slice 7.7) and the export's answers (GST-7). Join the caller's transaction ({@code MANDATORY}, LLD §7.1).
 */
@Service
class InvitationReadQueries implements InvitationQueries, RsvpQueries {

    private final InvitationSql invitations;
    private final RsvpSql rsvp;

    InvitationReadQueries(InvitationSql invitations, RsvpSql rsvp) {
        this.invitations = invitations;
        this.rsvp = rsvp;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public InvitationCounts counts(WeddingId wedding) {
        Map<DisplayState, Integer> byState = new HashMap<>();
        int everResponded = 0;
        for (InvitationSql.StateCount c : invitations.displayStateCounts(wedding.value())) {
            byState.put(DisplayState.valueOf(c.state()), c.invitations());
            everResponded += c.everResponded();
        }
        return new InvitationCounts(byState.getOrDefault(DisplayState.NOT_SENT, 0),
                byState.getOrDefault(DisplayState.SENDING, 0), byState.getOrDefault(DisplayState.SENT, 0),
                byState.getOrDefault(DisplayState.FAILED, 0), byState.getOrDefault(DisplayState.OPENED, 0),
                byState.getOrDefault(DisplayState.RESPONDED, 0), byState.getOrDefault(DisplayState.REVOKED, 0),
                everResponded);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public RsvpTotals totals(WeddingId wedding) {
        int attending = 0;
        int declined = 0;
        int withoutMeal = 0;
        Map<UUID, Integer> byMeal = new HashMap<>();
        for (RsvpSql.AnswerCount c : rsvp.answerCounts(wedding.value())) {
            if (!c.attending()) {
                declined += c.guests();
                continue;
            }
            attending += c.guests();
            if (c.mealOptionId() == null) {
                withoutMeal += c.guests();
            } else {
                byMeal.merge(c.mealOptionId(), c.guests(), Integer::sum);
            }
        }
        return new RsvpTotals(attending, declined, byMeal, withoutMeal);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, Attendance> attendance(WeddingId wedding, Collection<GuestId> guests) {
        Map<UUID, Boolean> answers = rsvp.attendingOf(wedding.value(), guests.stream().map(GuestId::value).toList());
        Map<GuestId, Attendance> result = new HashMap<>();
        guests.forEach(g -> result.put(g, of(answers.get(g.value()))));
        return result;
    }

    /** Not marked read-only: it takes a row lock (L2). */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Attendance lockAttendanceForSeating(WeddingId wedding, HouseholdId household, GuestId guest) {
        if (!rsvp.shareLockInvitation(wedding.value(), household.value())) {   // L2 FOR SHARE
            return Attendance.NO_ANSWER;
        }
        return of(rsvp.attending(wedding.value(), guest.value()));             // new statement, fresh snapshot
    }

    /** Not marked read-only: it takes row locks (L2, ascending invitation id). */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<GuestId, Attendance> lockAttendanceForSeating(WeddingId wedding, Collection<HouseholdId> households,
                                                             Collection<GuestId> guests) {
        rsvp.shareLockInvitations(wedding.value(),                                         // L2 FOR SHARE, asc id
                households.stream().map(HouseholdId::value).distinct().toList());
        // An answer exists only under its household's invitation (D-32), so a household without
        // one simply has no answers: NO_ANSWER, as in the single-guest form.
        Map<UUID, Boolean> answers = rsvp.attendingOf(wedding.value(),                     // new statement
                guests.stream().map(GuestId::value).distinct().toList());
        Map<GuestId, Attendance> result = new HashMap<>();
        guests.forEach(g -> result.put(g, of(answers.get(g.value()))));
        return result;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Set<GuestId> attendingGuestIds(WeddingId wedding) {
        return rsvp.guestsAnswered(wedding.value(), true).stream().map(GuestId::of).collect(Collectors.toSet());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, RsvpExportAnswer> answersForExport(WeddingId wedding) {
        Map<GuestId, RsvpExportAnswer> result = new HashMap<>();
        for (RsvpSql.ResponseRow r : rsvp.allResponses(wedding.value())) {
            result.put(GuestId.of(r.guestId()), new RsvpExportAnswer(of(r.attending()),
                    Optional.ofNullable(r.mealOptionId()), Optional.ofNullable(r.dietaryNotes())));
        }
        return result;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<RsvpActivity> recentActivity(WeddingId wedding, int limit, long offset) {
        return rsvp.activity(wedding.value(), limit, offset).stream()
                .map(r -> new RsvpActivity(r.id(), r.invitationId(), HouseholdId.of(r.householdId()), r.submittedAt(),
                        Optional.ofNullable(r.personalGuestId()).map(GuestId::of),
                        r.nowAttending() == null ? Optional.empty()
                                : Optional.of(new ActivitySummary(r.nowAttending(), r.nowDeclined(),
                                        r.plusOnesAdded(), r.plusOnesRemoved(), r.mealChanges()))))
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public long activityCount(WeddingId wedding) {
        return rsvp.countActivity(wedding.value());
    }

    private static Attendance of(Boolean attending) {
        if (attending == null) {
            return Attendance.NO_ANSWER;
        }
        return attending ? Attendance.ATTENDING : Attendance.DECLINED;
    }
}
