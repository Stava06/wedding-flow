package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.ai.AdvisorException;
import com.weddingflow.seating.internal.ai.AdvisorReply;
import com.weddingflow.seating.internal.ai.SeatingAdvisor;
import com.weddingflow.seating.internal.ai.SeatingAiProperties;
import com.weddingflow.seating.internal.ai.SuggestionPrompt;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.AddedTables;
import com.weddingflow.seating.internal.domain.suggest.FamilyTables;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;
import com.weddingflow.seating.internal.domain.suggest.WarningFix;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql;
import com.weddingflow.seating.internal.persistence.SuggestionSql.SuggestionRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

/**
 * Generates one suggestion in the background (D-103; LLD §3.5, "AI seating suggestion"):
 * <ol>
 *   <li>after the creating transaction commits, a virtual thread waits for one of
 *       {@code max-concurrent} permits; a run that waited so long that the AI call could no longer
 *       end before {@code stale-after} fails as TIMED_OUT without calling out;</li>
 *   <li><b>prepare</b>, one short transaction bound to the wedding ({@link TenantContext#callAs},
 *       RLS): {@code PENDING → RUNNING} (conditional: a discarded suggestion is gone), the plan's
 *       snapshot as a {@link SeatingModel} and its revision, and the aliased request; returns DTOs
 *       only, never entities;</li>
 *   <li>the Claude call, <b>outside</b> any transaction (it can take a minute);</li>
 *   <li>the checker ({@link SeatingChecker#repair}): the AI's proposal minus everything that breaks
 *       a hard rule, plus a greedy pass;</li>
 *   <li><b>finish</b>, another short transaction: {@code RUNNING → READY} with the draft, or
 *       {@code FAILED} with a closed code; 0 rows means it was discarded or timed out meanwhile,
 *       and the result is dropped.</li>
 * </ol>
 * The usage log line carries ids, counts and token numbers only (no names, no request text).
 */
@Component
public class SuggestionRunner implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SuggestionRunner.class);

    private final SuggestionSql suggestions;
    private final SeatingSql sql;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingAdvisor advisor;
    private final TenantContext tenant;
    private final TransactionTemplate transactions;
    private final JsonMapper json;
    private final Clock clock;
    private final Semaphore permits;
    private final java.time.Duration staleAfter;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    SuggestionRunner(SuggestionSql suggestions, SeatingSql sql, GuestSeating guests, SeatingAttendance attendance,
                     SeatingAdvisor advisor, TenantContext tenant, PlatformTransactionManager transactionManager,
                     JsonMapper json, Clock clock, SeatingAiProperties properties) {
        this.suggestions = suggestions;
        this.sql = sql;
        this.guests = guests;
        this.attendance = attendance;
        this.advisor = advisor;
        this.tenant = tenant;
        this.transactions = new TransactionTemplate(transactionManager);
        this.json = json;
        this.clock = clock;
        this.permits = new Semaphore(Math.max(1, properties.maxConcurrent()), true);
        this.staleAfter = properties.staleAfter();
    }

    /** A run past {@code stale-after} already reads as TIMED_OUT; its late result must not change that. */
    private Instant staleCutoff(Instant now) {
        return now.minus(staleAfter);
    }

    /**
     * The latest creation time a run may have to still start the AI call (#84 review): the call can
     * take {@link SeatingAdvisor#maxCallTime()}, and must end before {@code stale-after}, or its paid
     * answer is dropped. A run that waited for a permit past this point fails as TIMED_OUT without
     * calling out.
     */
    private Instant startCutoff(Instant now) {
        return now.minus(staleAfter.minus(advisor.maxCallTime()));
    }

    /**
     * On shutdown, queued and running suggestions are interrupted rather than abandoned; one that
     * can't be marked FAILED in time reads as TIMED_OUT once {@code stale-after} has passed.
     */
    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    /** Runs the suggestion once the current transaction commits (never on rollback). */
    void startAfterCommit(WeddingId wedding, UUID suggestion) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                executor.execute(() -> run(wedding, suggestion));
            }
        });
    }

    /** One run; never throws. Public for tests that drive a run on their own thread. */
    public void run(WeddingId wedding, UUID suggestion) {
        try {
            permits.acquire();
        } catch (InterruptedException e) {                       // shutting down while queued
            Thread.currentThread().interrupt();
            finishFailed(wedding, suggestion, "INTERNAL_ERROR", AdvisorReply.Usage.NONE);
            return;
        }
        try {
            generate(wedding, suggestion);
        } catch (RuntimeException e) {
            log.warn("seating suggestion {} failed: {}", suggestion, e.getClass().getSimpleName());
            finishFailed(wedding, suggestion, "INTERNAL_ERROR", AdvisorReply.Usage.NONE);
        } finally {
            permits.release();
        }
    }

    /**
     * {@code maxTables}: the hall's table limit when one is set (D-118), for {@code HALL_FULL};
     * {@code fix}: SEAT-23's warnings and seats, for {@code FIX_WARNINGS} only.
     */
    private record Prepared(SeatingModel model, SuggestionPrompt prompt, String failure, Integer maxTables,
                            WarningSeats fix) {

        Prepared(SeatingModel model, SuggestionPrompt prompt, String failure, Integer maxTables) {
            this(model, prompt, failure, maxTables, null);
        }
    }

    private void generate(WeddingId wedding, UUID suggestion) {
        Prepared prepared = inWedding(wedding, () -> prepare(wedding, suggestion));
        if (prepared == null) {
            return;                                                    // discarded or no longer PENDING
        }
        if (prepared.failure() != null) {
            finishFailed(wedding, suggestion, prepared.failure(), AdvisorReply.Usage.NONE);
            return;
        }
        if (prepared.fix() != null) {
            fix(wedding, suggestion, prepared);
            return;
        }
        AdvisorReply reply;
        try {
            reply = advisor.propose(prepared.prompt().request());
        } catch (AdvisorException e) {
            logUsage(suggestion, e.usage(), "failed " + e.failure());
            finishFailed(wedding, suggestion, e.failure().name(), e.usage());
            return;
        }
        SuggestionPrompt.Mapped mapped = prepared.prompt().map(reply);
        SeatingChecker.Outcome outcome = AddedTables.finish(prepared.model(),                          // D-120
                FamilyTables.arrange(prepared.model(),                                                // D-116 (b)
                        SeatingChecker.repair(prepared.model(), mapped.proposal())), mapped.shapes());
        SuggestionDraft draft = draft(mapped, outcome, prepared.maxTables(), prepared.model());
        String result = json.writeValueAsString(draft);
        Integer updated = inWedding(wedding, () -> suggestions.markReady(wedding.value(), suggestion, result,
                mapped.summary().isBlank() ? null : mapped.summary(), tokens(reply.usage().inputTokens()),
                tokens(reply.usage().outputTokens()), clock.instant(), staleCutoff(clock.instant())));
        logUsage(suggestion, reply.usage(), "placed=" + outcome.placed().size() + " unplaced="
                + outcome.unplaced().size() + " repaired=" + draft.repaired() + " droppedAliases="
                + mapped.droppedAliases() + " tablesAdded=" + outcome.added().size() + " tablesRemoved="
                + outcome.removed().size() + " capacitiesRaised=" + outcome.raised().size());
        if (updated == null || updated == 0) {
            log.info("seating suggestion {} was discarded or timed out while running; result dropped", suggestion);
        }
    }

    private Prepared prepare(WeddingId wedding, UUID id) {
        SuggestionRow row = suggestions.suggestion(wedding.value(), id).orElse(null);
        if (row == null || row.status() != SuggestionSql.Status.PENDING) {
            return null;
        }
        Instant now = clock.instant();
        if (row.createdAt().isBefore(startCutoff(now))) {
            return new Prepared(null, null, "TIMED_OUT", null);              // waited too long for a permit
        }
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        String revision = SuggestionModels.revision(tables, seats);
        if (suggestions.markRunning(wedding.value(), id, revision, now, startCutoff(now)) == 0) {
            return null;
        }
        Set<GuestId> attending = attendance.attendingGuestIds(wedding);
        Set<GuestId> involved = new HashSet<>(attending);
        seats.forEach(s -> involved.add(GuestId.of(s.guestId())));
        if (row.mode() == SuggestionMode.FIX_WARNINGS) {
            involved.retainAll(seats.stream().map(s -> GuestId.of(s.guestId())).toList());   // the seated only
            return prepareFix(wedding, row, tables, seats, attending, guests.seatingGuests(wedding, involved),
                    involved);
        }
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding, involved);
        Map<UUID, AssignmentRow> seatOf = new LinkedHashMap<>();
        seats.forEach(s -> seatOf.put(s.guestId(), s));
        Map<UUID, Boolean> movable = new LinkedHashMap<>();
        List<AssignmentRow> fixed = new ArrayList<>();
        // D-111: households with an attending adult or child, whom a lone infant may join on "Start over".
        Set<com.weddingflow.shared.HouseholdId> families = new HashSet<>();
        attending.stream().map(details::get).filter(d -> d != null && d.ageGroup() != AgeGroup.INFANT)
                .forEach(d -> families.add(d.householdId()));
        for (GuestId g : attending) {
            SeatingGuest guest = details.get(g);
            AssignmentRow seat = seatOf.get(g.value());
            boolean startOver = row.mode() == SuggestionMode.START_OVER;
            boolean placeable = guest != null && (seat == null
                    || (startOver && !seat.needsAttention())
                    || (startOver && SuggestionModels.loneInfant(seat) && families.contains(guest.householdId())));
            if (placeable) {
                movable.put(g.value(), guest.needsSeat());
            }
        }
        seats.stream().filter(s -> !movable.containsKey(s.guestId())).forEach(fixed::add);
        if (movable.isEmpty()) {
            return new Prepared(null, null, "NOTHING_TO_SEAT", null);
        }
        List<SeatingSql.VenueItemRow> items = sql.venueItems(wedding.value());
        Optional<SeatingSql.PlanRow> plan = sql.plan(wedding.value());
        int capacity = plan.map(SeatingSql.PlanRow::defaultTableCapacity)
                .orElse(SeatingPlanService.DEFAULT_TABLE_CAPACITY);
        Integer maxTables = plan.map(SeatingSql.PlanRow::maxTables).orElse(null);
        // D-118: never more tables than the hall's limit (unlocked read; apply re-checks under L5a).
        int limit = plan.map(TableService::tableLimit).orElse(TableService.MAX_TABLES);
        List<SeatingModel.Table> slots = SuggestionModels.slots(tables, items, slotCount(movable, details, capacity),
                capacity, limit);
        if (tables.isEmpty() && slots.isEmpty()) {
            return new Prepared(null, null, "NO_TABLES", null);          // the venue's table limit leaves no room
        }
        SeatingModel model = SuggestionModels.build(tables, items, details, movable, fixed,
                suggestions.rules(wedding.value()), suggestions.pins(wedding.value()), slots,
                guests.linksAmong(wedding, involved));                                                // D-116 (d)
        Map<java.util.UUID, String> tagNames = guests.tagNames(wedding, SuggestionModels.tagIds(model));
        Map<java.util.UUID, String> relationTypeNames = guests.relationTypeNames(wedding,
                SuggestionModels.relationTypeIds(model));                                             // D-116
        SuggestionPrompt prompt = SuggestionPrompt.build(model, row.mode(), tagNames, relationTypeNames,
                suggestions.instructions(wedding.value()).orElse(null), json);
        return new Prepared(model, prompt, null, maxTables);
    }

    /**
     * SEAT-23: the model of a "Fix warnings" run. Fails {@code NOTHING_TO_FIX} when the plan has no
     * warning. The guests flagged as declined are left out (the fix unseats them); the movable guests
     * are the attending guests at tables still over capacity and the infants flagged without family,
     * each at its current seat; new tables may be added for the guests moved off a full table.
     */
    private Prepared prepareFix(WeddingId wedding, SuggestionRow row, List<TableRow> tables, List<AssignmentRow> seats,
                                Set<GuestId> attending, Map<GuestId, SeatingGuest> details, Set<GuestId> involved) {
        WarningSeats fix = WarningSeats.of(tables, seats, attending, details);
        if (fix.warnings().isEmpty()) {
            return new Prepared(null, null, "NOTHING_TO_FIX", null);
        }
        List<SeatingSql.VenueItemRow> items = sql.venueItems(wedding.value());
        Optional<SeatingSql.PlanRow> plan = sql.plan(wedding.value());
        int capacity = plan.map(SeatingSql.PlanRow::defaultTableCapacity)
                .orElse(SeatingPlanService.DEFAULT_TABLE_CAPACITY);
        int limit = plan.map(TableService::tableLimit).orElse(TableService.MAX_TABLES);
        List<SeatingModel.Table> slots = SuggestionModels.slots(tables, items,
                slotCount(fix.movable(), details, capacity), capacity, limit);
        SeatingModel model = SuggestionModels.build(tables, items, details, fix.movable(), fix.fixed(),
                suggestions.rules(wedding.value()), suggestions.pins(wedding.value()), slots,
                guests.linksAmong(wedding, involved), fix.current());
        SuggestionPrompt prompt = null;
        if (!fix.movable().isEmpty()) {                 // only declined seats: nothing to ask the AI
            prompt = SuggestionPrompt.build(model, row.mode(), guests.tagNames(wedding, SuggestionModels.tagIds(model)),
                    guests.relationTypeNames(wedding, SuggestionModels.relationTypeIds(model)),
                    suggestions.instructions(wedding.value()).orElse(null), json);
        }
        return new Prepared(model, prompt, null, plan.map(SeatingSql.PlanRow::maxTables).orElse(null), fix);
    }

    /**
     * SEAT-23: a "Fix warnings" run. The AI proposes moves (no AI call when the only warnings are
     * declined seats); {@link WarningFix#proposal} keeps everyone else in place, the checker repairs
     * it (it never leaves a seated guest without a seat), and the draft lists every change with why.
     */
    private void fix(WeddingId wedding, UUID suggestion, Prepared prepared) {
        SeatingModel model = prepared.model();
        SuggestionPrompt.Mapped mapped;
        AdvisorReply.Usage usage = AdvisorReply.Usage.NONE;
        if (prepared.prompt() == null) {
            mapped = new SuggestionPrompt.Mapped(Map.of(), Map.of(), Map.of(), "", 0);
        } else {
            try {
                AdvisorReply reply = advisor.propose(prepared.prompt().request());
                usage = reply.usage();
                mapped = prepared.prompt().map(reply);
            } catch (AdvisorException e) {
                logUsage(suggestion, e.usage(), "failed " + e.failure());
                finishFailed(wedding, suggestion, e.failure().name(), e.usage());
                return;
            }
        }
        SeatingChecker.Outcome outcome = AddedTables.finish(model, FamilyTables.arrange(model,
                SeatingChecker.repair(model, WarningFix.proposal(model, mapped.proposal()))), mapped.shapes());
        List<WarningFix.Move> moves = WarningFix.moves(model, outcome);
        List<SuggestionDraft.Move> draftMoves = new ArrayList<>();
        prepared.fix().declined().forEach(d -> draftMoves.add(new SuggestionDraft.Move(d.guestId(), d.tableId(), null,
                WarningFix.MoveReason.DECLINED, null)));
        moves.forEach(m -> draftMoves.add(new SuggestionDraft.Move(m.guest(), m.from(), m.to(), m.reason(),
                mapped.moveNotes().get(m.guest()))));
        Set<UUID> movedTo = new HashSet<>();
        moves.forEach(m -> movedTo.add(m.to()));
        List<SuggestionDraft.Seat> seats = moves.stream().map(m -> new SuggestionDraft.Seat(m.guest(), m.to())).toList();
        int repaired = 0;                               // the AI's moves the checker changed, and its own moves
        for (UUID guest : model.movable()) {
            UUID asked = mapped.proposed().getOrDefault(guest, model.current().get(guest));
            if (!asked.equals(outcome.placed().get(guest))) {
                repaired++;
            }
        }
        Set<UUID> raisedTables = new HashSet<>();
        outcome.raised().forEach(c -> raisedTables.add(c.table()));
        List<SuggestionDraft.TableNote> notes = mapped.tableNotes().entrySet().stream()
                .filter(e -> movedTo.contains(e.getKey()) || raisedTables.contains(e.getKey())
                        || model.current().containsValue(e.getKey()))
                .map(e -> new SuggestionDraft.TableNote(e.getKey(), e.getValue())).toList();
        SuggestionDraft draft = new SuggestionDraft(seats, List.of(), notes, mapped.droppedAliases(), repaired,
                outcome.added().stream().map(t -> new SuggestionDraft.AddedTable(t.id(), t.number(), t.capacity(),
                        t.shape(), t.x(), t.y())).toList(),
                List.of(), outcome.raised().stream().map(c -> new SuggestionDraft.CapacityChange(c.table(), c.from(),
                        c.to(), c.reason())).toList(),
                draftMoves, prepared.fix().settled(model, outcome));
        String result = json.writeValueAsString(draft);
        AdvisorReply.Usage used = usage;
        Integer updated = inWedding(wedding, () -> suggestions.markReady(wedding.value(), suggestion, result,
                mapped.summary().isBlank() ? null : mapped.summary(), tokens(used.inputTokens()),
                tokens(used.outputTokens()), clock.instant(), staleCutoff(clock.instant())));
        logUsage(suggestion, usage, "fix moves=" + moves.size() + " unseated=" + prepared.fix().declined().size()
                + " repaired=" + repaired + " droppedAliases=" + mapped.droppedAliases() + " tablesAdded="
                + outcome.added().size() + " capacitiesRaised=" + outcome.raised().size());
        if (updated == null || updated == 0) {
            log.info("seating suggestion {} was discarded or timed out while running; result dropped", suggestion);
        }
    }

    /**
     * D-115: how many tables the suggestion may add at most (before the venue's limit): one per
     * household to seat, plus the tables the seats would fill. Enough for any packing the checker
     * can make (every unit fits one table of the default size, or is a single guest).
     */
    private static int slotCount(Map<UUID, Boolean> movable, Map<GuestId, SeatingGuest> details, int capacity) {
        long households = movable.keySet().stream().map(g -> details.get(GuestId.of(g)))
                .filter(java.util.Objects::nonNull).map(SeatingGuest::householdId).distinct().count();
        long seats = movable.values().stream().filter(Boolean::booleanValue).count();
        return (int) Math.min(Integer.MAX_VALUE, households + (seats + capacity - 1) / Math.max(1, capacity));
    }

    private static SuggestionDraft draft(SuggestionPrompt.Mapped mapped, SeatingChecker.Outcome outcome,
                                         Integer maxTables, SeatingModel model) {
        int tables = model.tables().size();
        Map<UUID, TableShape> shapes = new HashMap<>();
        model.tables().forEach(t -> shapes.put(t.id(), t.shape()));
        outcome.added().forEach(t -> shapes.put(t.id(), t.shape()));
        List<SuggestionDraft.Seat> seats = outcome.placed().entrySet().stream()
                .map(e -> new SuggestionDraft.Seat(e.getKey(), e.getValue())).toList();
        int tablesAfter = tables - outcome.removed().size() + outcome.added().size();
        List<SuggestionDraft.Unseated> unplaced = outcome.unplaced().stream()
                .map(u -> new SuggestionDraft.Unseated(u.guest(), u.reason().inHall(maxTables, tablesAfter),
                        mapped.unplacedNotes().get(u.guest())))
                .toList();
        Set<UUID> usedTables = new HashSet<>(outcome.placed().values());
        List<SuggestionDraft.TableNote> notes = mapped.tableNotes().entrySet().stream()
                .filter(e -> usedTables.contains(e.getKey()))
                .filter(e -> !claimsWrongShape(e.getValue(), shapes.get(e.getKey())))     // D-120 (c)
                .map(e -> new SuggestionDraft.TableNote(e.getKey(), e.getValue())).toList();
        int repaired = 0;
        for (Map.Entry<UUID, UUID> e : mapped.proposed().entrySet()) {
            if (!e.getValue().equals(outcome.placed().get(e.getKey()))) {
                repaired++;
            }
        }
        for (UUID guest : outcome.placed().keySet()) {
            if (!mapped.proposed().containsKey(guest)) {
                repaired++;
            }
        }
        List<SuggestionDraft.AddedTable> added = outcome.added().stream()
                .map(t -> new SuggestionDraft.AddedTable(t.id(), t.number(), t.capacity(), t.shape(), t.x(), t.y()))
                .toList();
        List<SuggestionDraft.CapacityChange> raised = outcome.raised().stream()
                .map(c -> new SuggestionDraft.CapacityChange(c.table(), c.from(), c.to(), c.reason())).toList();
        return new SuggestionDraft(seats, unplaced, notes, mapped.droppedAliases(), repaired, added,
                outcome.removed(), raised);
    }

    private static final java.util.regex.Pattern RECTANGULAR =
            java.util.regex.Pattern.compile("rectang|\\blong table", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * D-120 (c): a note never claims what the draft doesn't do. A note that calls a round table
     * rectangular (the AI said so, but didn't set the shape, or the checker opened another table)
     * is left out rather than shown wrong.
     */
    static boolean claimsWrongShape(String note, TableShape shape) {
        return shape == TableShape.ROUND && note != null && RECTANGULAR.matcher(note).find();
    }

    private void finishFailed(WeddingId wedding, UUID suggestion, String code, AdvisorReply.Usage usage) {
        try {
            inWedding(wedding, () -> suggestions.markFailed(wedding.value(), suggestion, code,
                    tokens(usage.inputTokens()), tokens(usage.outputTokens()), clock.instant(),
                    staleCutoff(clock.instant())));
        } catch (RuntimeException e) {
            log.warn("seating suggestion {} not marked failed: {}", suggestion, e.getClass().getSimpleName());
        }
    }

    private static void logUsage(UUID suggestion, AdvisorReply.Usage usage, String outcome) {
        log.info("seating suggestion {} model={} input_tokens={} output_tokens={} cache_read_tokens={} "
                        + "cache_write_tokens={} {}", suggestion, usage.model(), usage.inputTokens(),
                usage.outputTokens(), usage.cacheReadTokens(), usage.cacheWriteTokens(), outcome);
    }

    private static int tokens(long count) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, count));
    }

    private <T> T inWedding(WeddingId wedding, java.util.function.Supplier<T> work) {
        return tenant.callAs(wedding, () -> transactions.execute(status -> work.get()));
    }
}
