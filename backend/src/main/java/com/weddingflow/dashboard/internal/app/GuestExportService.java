package com.weddingflow.dashboard.internal.app;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.dashboard.internal.domain.GuestCsv;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.GuestExportRow;
import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.invitation.RsvpQueries.Attendance;
import com.weddingflow.invitation.RsvpQueries.RsvpExportAnswer;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingQueries;
import com.weddingflow.wedding.WeddingQueries.MealOptionRef;

/**
 * {@code exportGuests} (GST-7, PRV-5; API.md §B5, LLD §3.8). {@code EDITOR}+ (D-42) with
 * {@code READ} intent, so it works on every status (D-37). A read-write transaction: the audit
 * entry {@code GUESTS_EXPORTED} is written, and commits, before any byte reaches the client. The
 * file is built in memory (≤ 1,000 guests per wedding, A-03, well under 1 MB) rather than
 * streamed, so a failure can't leave a half-written download. W4 (API.md §A8): 20 an hour per
 * user, then 429 before anything is read or audited.
 *
 * <p>The RSVP and seating columns come from one query each, joined in memory by guest id (no
 * per-row query): {@code RsvpQueries.answersForExport} (notes included: the export is
 * {@code EDITOR}+, D-42, D-57), {@code WeddingQueries.mealOptions} for the meal names (retired
 * options included) and {@code SeatingQueries.tableNames}. Every read is scoped to this wedding.
 */
@Service
public class GuestExportService {

    private final WeddingAccess access;
    private final GuestQueries guests;
    private final RsvpQueries rsvp;
    private final SeatingQueries seating;
    private final WeddingQueries weddings;
    private final AuditLog audit;
    private final Clock clock;
    private final RateLimiter limits;

    GuestExportService(WeddingAccess access, GuestQueries guests, RsvpQueries rsvp, SeatingQueries seating,
                       WeddingQueries weddings, AuditLog audit, Clock clock, RateLimiter limits) {
        this.limits = limits;
        this.access = access;
        this.guests = guests;
        this.rsvp = rsvp;
        this.seating = seating;
        this.weddings = weddings;
        this.audit = audit;
        this.clock = clock;
    }

    public record GuestExport(String fileName, byte[] content) {
    }

    @RetryOnTransientDbError
    @Transactional
    public GuestExport export(WeddingId wedding) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        limits.consume(RateLimit.W4, ctx.userId().value().toString());
        List<GuestExportRow> rows = guests.exportRows(wedding);
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()), AuditAction.GUESTS_EXPORTED,
                Optional.of(new TargetRef("WEDDING", wedding.value())),
                new AuditDetails(Map.of(), Map.of("guests", rows.size()))));
        LocalDate today = LocalDate.ofInstant(clock.instant(), ctx.zone());
        return new GuestExport("guests-" + today + ".csv", GuestCsv.write(rows, answers(wedding)));
    }

    private Map<GuestId, GuestCsv.Answers> answers(WeddingId wedding) {
        Map<GuestId, RsvpExportAnswer> stored = rsvp.answersForExport(wedding);
        Map<GuestId, String> tables = seating.tableNames(wedding);
        Map<UUID, String> meals = weddings.mealOptions(wedding).stream()
                .collect(Collectors.toMap(MealOptionRef::id, MealOptionRef::name));
        Map<GuestId, GuestCsv.Answers> result = new HashMap<>();
        Set<GuestId> guestIds = new HashSet<>(stored.keySet());
        guestIds.addAll(tables.keySet());
        for (GuestId guest : guestIds) {
            Optional<RsvpExportAnswer> answer = Optional.ofNullable(stored.get(guest));
            result.put(guest, new GuestCsv.Answers(
                    answer.map(a -> a.attendance().name()).orElse(Attendance.NO_ANSWER.name()),
                    answer.flatMap(RsvpExportAnswer::mealOptionId).map(meals::get).orElse(""),
                    answer.flatMap(RsvpExportAnswer::dietaryNotes).orElse(""),
                    tables.getOrDefault(guest, "")));
        }
        return result;
    }
}
