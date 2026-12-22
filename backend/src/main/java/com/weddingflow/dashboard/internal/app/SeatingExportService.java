package com.weddingflow.dashboard.internal.app;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.dashboard.internal.domain.SeatingCsv;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.GuestExportRow;
import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.invitation.RsvpQueries.RsvpExportAnswer;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.SeatingQueries.ChartSeat;
import com.weddingflow.seating.SeatingQueries.ChartTable;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingQueries;
import com.weddingflow.wedding.WeddingQueries.MealOptionRef;

/**
 * {@code exportSeating} (SEAT-10; API.md §B5): the seating chart as CSV for the caterer or venue.
 * Same rules as {@link GuestExportService}: {@code EDITOR}+ with {@code READ} intent (D-42; the file
 * carries dietary notes, which a {@code VIEWER} never sees, D-57/D-67), the W4 bucket it shares with
 * the guest export (20 exports an hour per user), and the audit entry {@code SEATING_EXPORTED}
 * committed before any byte reaches the client. Built in memory (≤ 150 tables, ≤ 1,000 guests).
 *
 * <p>Composed from the owners' query APIs, one query each, joined by guest id: tables and seats
 * from {@code SeatingQueries.chart}, names and age groups from {@code GuestQueries.exportRows},
 * meals and notes from {@code RsvpQueries.answersForExport}, meal names from
 * {@code WeddingQueries.mealOptions}. Every read is scoped to this wedding.
 */
@Service
public class SeatingExportService {

    private final WeddingAccess access;
    private final GuestQueries guests;
    private final RsvpQueries rsvp;
    private final SeatingQueries seating;
    private final WeddingQueries weddings;
    private final AuditLog audit;
    private final Clock clock;
    private final RateLimiter limits;

    SeatingExportService(WeddingAccess access, GuestQueries guests, RsvpQueries rsvp, SeatingQueries seating,
                         WeddingQueries weddings, AuditLog audit, Clock clock, RateLimiter limits) {
        this.access = access;
        this.guests = guests;
        this.rsvp = rsvp;
        this.seating = seating;
        this.weddings = weddings;
        this.audit = audit;
        this.clock = clock;
        this.limits = limits;
    }

    public record SeatingExport(String fileName, byte[] content) {
    }

    @RetryOnTransientDbError
    @Transactional
    public SeatingExport export(WeddingId wedding) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        limits.consume(RateLimit.W4, ctx.userId().value().toString());
        List<ChartTable> chart = seating.chart(wedding);
        int seated = chart.stream().mapToInt(t -> t.seats().size()).sum();
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()), AuditAction.SEATING_EXPORTED,
                Optional.of(new TargetRef("WEDDING", wedding.value())),
                new AuditDetails(Map.of(), Map.of("tables", chart.size(), "guests", seated))));
        LocalDate today = LocalDate.ofInstant(clock.instant(), ctx.zone());
        return new SeatingExport("seating-" + today + ".csv", csv(wedding, chart));
    }

    private byte[] csv(WeddingId wedding, List<ChartTable> chart) {
        // exportRows is ordered by household, then name: that order is kept within each table.
        List<GuestExportRow> rows = guests.exportRows(wedding);
        Map<GuestId, Integer> order = new HashMap<>();
        Map<GuestId, GuestExportRow> byId = new HashMap<>();
        for (GuestExportRow row : rows) {
            order.put(row.guestId(), order.size());
            byId.put(row.guestId(), row);
        }
        Map<GuestId, RsvpExportAnswer> answers = rsvp.answersForExport(wedding);
        List<MealOptionRef> options = weddings.mealOptions(wedding);
        Map<UUID, String> mealNames = new HashMap<>();
        options.forEach(o -> mealNames.put(o.id(), o.name()));

        Set<UUID> chosen = new HashSet<>();
        List<SeatingCsv.Table> tables = new ArrayList<>();
        for (ChartTable table : chart) {
            List<SeatingCsv.Guest> seated = new ArrayList<>();
            table.seats().stream()
                    .filter(s -> byId.containsKey(s.guestId()))
                    .sorted(Comparator.comparingInt((ChartSeat s) -> order.get(s.guestId())))
                    .forEach(seat -> {
                        GuestExportRow guest = byId.get(seat.guestId());
                        Optional<RsvpExportAnswer> answer = Optional.ofNullable(answers.get(seat.guestId()));
                        Optional<UUID> meal = answer.flatMap(RsvpExportAnswer::mealOptionId);
                        meal.ifPresent(chosen::add);
                        seated.add(new SeatingCsv.Guest(
                                guest.lastName().map(last -> guest.firstName() + " " + last).orElse(guest.firstName()),
                                guest.ageGroup(), seat.takesSeat(), meal,
                                meal.map(id -> mealNames.getOrDefault(id, "")).orElse(""),
                                answer.flatMap(RsvpExportAnswer::dietaryNotes).orElse("")));
                    });
            tables.add(new SeatingCsv.Table(table.number(), table.name(), table.capacity(), seated));
        }
        // Every active option, plus a retired one only when a seated guest still has it (WED-5).
        List<SeatingCsv.MealColumn> meals = options.stream()
                .filter(o -> o.active() || chosen.contains(o.id()))
                .map(o -> new SeatingCsv.MealColumn(o.id(), o.name()))
                .toList();
        return SeatingCsv.write(tables, meals);
    }
}
