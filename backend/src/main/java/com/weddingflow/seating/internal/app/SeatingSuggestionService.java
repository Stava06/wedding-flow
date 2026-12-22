package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.guest.GuestSeating.SeatRequirement;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.ai.NoteText;
import com.weddingflow.seating.internal.ai.SeatingAdvisor;
import com.weddingflow.seating.internal.ai.SeatingAiProperties;
import com.weddingflow.seating.internal.domain.FamilySeating;
import com.weddingflow.seating.internal.domain.FloorSpots;
import com.weddingflow.seating.internal.domain.SeatingTable;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;
import com.weddingflow.seating.internal.domain.suggest.UnplacedReason;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingTableRepository;
import com.weddingflow.seating.internal.persistence.SuggestionSql;
import com.weddingflow.seating.internal.persistence.SuggestionSql.Status;
import com.weddingflow.seating.internal.persistence.SuggestionSql.SuggestionRow;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * The AI seating suggestion's lifecycle (API.md §B9a; SEAT-18…23, D-101…D-104): create (one at a
 * time per wedding, at most 10 a day, W6), read, list, discard, and apply in one transaction under
 * the seating invariants (CONCURRENCY §4d). Generation itself is {@link SuggestionRunner}'s.
 *
 * <p><b>Apply, when the plan changed since the draft</b> (D-103; the design choice): a
 * {@code FILL_EMPTY} draft applies every seat that still holds under the current plan and the
 * hard rules, and reports the rest ({@code skipped}, with reasons; {@code planChanged: true}),
 * because it only adds seats and the couple saw exactly those. A {@code START_OVER} draft would
 * also remove seats, possibly ones made after the preview, so it is refused with 409
 * {@code suggestion-outdated} and nothing changes; the SPA offers to suggest again.
 */
@Service
public class SeatingSuggestionService {

    /** The list shows this many, newest first. */
    static final int LIST_LIMIT = 10;
    /** Finished suggestions older than this are deleted when the wedding creates a new one. */
    static final Duration RETENTION = Duration.ofDays(30);

    private final WeddingAccess access;
    private final SuggestionSql suggestions;
    private final SeatingSql sql;
    private final GuestSeating guests;
    private final SeatingAttendance attendance;
    private final SeatingAdvisor advisor;
    private final SuggestionRunner runner;
    private final RateLimiter limits;
    private final AuditLog audit;
    private final JsonMapper json;
    private final Clock clock;
    private final Duration staleAfter;
    private final FamilyRule family;
    private final TableNaming naming;
    private final SeatingTableRepository tableRepository;

    SeatingSuggestionService(WeddingAccess access, SuggestionSql suggestions, SeatingSql sql, GuestSeating guests,
                             SeatingAttendance attendance, SeatingAdvisor advisor, SuggestionRunner runner,
                             RateLimiter limits, AuditLog audit, JsonMapper json, Clock clock,
                             SeatingAiProperties properties, FamilyRule family, TableNaming naming,
                             SeatingTableRepository tableRepository) {
        this.access = access;
        this.suggestions = suggestions;
        this.sql = sql;
        this.guests = guests;
        this.attendance = attendance;
        this.advisor = advisor;
        this.runner = runner;
        this.limits = limits;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.staleAfter = properties.staleAfter();
        this.family = family;
        this.naming = naming;
        this.tableRepository = tableRepository;
    }

    /**
     * A suggestion as the API shows it; {@code draft} is set for READY and APPLIED.
     *
     * @param tableNumbers     every table's number: the plan's, then the draft's added ones (D-115)
     * @param tableNames       every table's name after the draft (D-97 computed from the seats the
     *                         draft leaves, D-120; a custom name as typed): the plan's tables it
     *                         keeps and the ones it adds
     * @param text             the AI's stored text (notes, summary) for the couple, its references
     *                         resolved to names and table numbers ({@link NoteText}), capped
     */
    public record SuggestionView(SuggestionRow row, Status status, String errorCode, Optional<SuggestionDraft> draft,
                                 Map<UUID, Integer> tableNumbers, Map<UUID, UUID> currentTables,
                                 boolean planChanged, Map<UUID, TableNames.Name> tableNames,
                                 java.util.function.BiFunction<String, Integer, String> text) {

        public SuggestionView(SuggestionRow row, Status status, String errorCode, Optional<SuggestionDraft> draft,
                              Map<UUID, Integer> tableNumbers, Map<UUID, UUID> currentTables, boolean planChanged) {
            this(row, status, errorCode, draft, tableNumbers, currentTables, planChanged, Map.of(),
                    (stored, max) -> NoteText.resolve(stored, kind -> id -> null, max));
        }
    }

    public record SuggestionList(boolean available, List<SuggestionView> items) {
    }

    /**
     * @param skipped         draft guests not seated, and why
     * @param unseated        START_OVER: seats removed and not given back
     * @param addedTables     D-115: the tables created (the draft's ids) with the numbers they got
     * @param removedTables   D-115: the tables deleted, as they were (for an undo)
     * @param capacityChanges D-115: the capacities raised, from what they were
     */
    public record ApplyResult(UUID suggestionId, int seated, int unseated, List<SeatingChecker.Unplaced> skipped,
                              boolean planChanged, List<AddedTableResult> addedTables, List<TableRow> removedTables,
                              List<RaisedCapacity> capacityChanges, List<SeatChange> seatChanges) {
    }

    /** A table the apply created, where it was placed (D-99: a cell taken meanwhile moves it). */
    public record AddedTableResult(UUID tableId, int number, int capacity, com.weddingflow.seating.internal.domain.TableShape shape,
                                   int posX, int posY) {
    }

    /**
     * A raised capacity; {@code version} is the table's version after the raise, empty for a table the
     * apply created (D-110: the undo lowers it back with that version).
     */
    public record RaisedCapacity(UUID tableId, int from, int to, Optional<Long> version) {
    }

    /** A seat the apply changed: seated ({@code from} null), moved, or unseated ({@code to} null). */
    public record SeatChange(UUID guestId, UUID fromTableId, UUID toTableId) {
    }

    public boolean available() {
        return advisor.available();
    }

    // ---- create, read, discard --------------------------------------------------------------------

    @RetryOnTransientDbError
    @Transactional
    public SuggestionView create(WeddingId wedding, SuggestionMode mode) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (!advisor.available()) {
            throw new DomainProblem(ProblemType.AI_SUGGESTIONS_UNAVAILABLE,
                    "AI seating suggestions aren't available on this server.");
        }
        Instant now = clock.instant();
        UUID plan = sql.ensurePlan(wedding.value(), Ids.newId(), now);
        suggestions.failStale(wedding.value(), now.minus(staleAfter), now);
        suggestions.purgeFinished(wedding.value(), now.minus(RETENTION));
        active(wedding).ifPresent(running -> {
            throw inProgress(running);
        });
        String key = wedding.value().toString();
        limits.consume(RateLimit.W6, key);                       // after access and the cheap checks (API.md §A8)
        UUID id = Ids.newId();
        try {
            suggestions.insertSuggestion(id, wedding.value(), plan, mode, ctx.userId().value(), now);
        } catch (DuplicateKeyException e) {                      // a concurrent create won the one-active index
            limits.refund(RateLimit.W6, key);
            throw active(wedding).map(SeatingSuggestionService::inProgress)
                    .orElseGet(() -> new DomainProblem(ProblemType.SUGGESTION_IN_PROGRESS,
                            "A seating suggestion is already running."));
        }
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()),
                AuditAction.SEATING_SUGGESTION_REQUESTED, Optional.of(new TargetRef("SEATING_SUGGESTION", id)),
                new AuditDetails(Map.of("planId", plan), Map.of())));
        runner.startAfterCommit(wedding, id);
        return view(wedding, suggestions.suggestion(wedding.value(), id).orElseThrow(), now);
    }

    @Transactional(readOnly = true)
    public SuggestionView get(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return view(wedding, suggestions.suggestion(wedding.value(), id).orElseThrow(SeatingProblems::notFound),
                clock.instant());
    }

    @Transactional(readOnly = true)
    public SuggestionList list(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        Instant now = clock.instant();
        return new SuggestionList(advisor.available(), suggestions.suggestions(wedding.value(), LIST_LIMIT).stream()
                .map(r -> summaryView(r, now)).toList());
    }

    /** Deletes the suggestion; a running one's result is then dropped by the runner. */
    @RetryOnTransientDbError
    @Transactional
    public void discard(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (suggestions.deleteSuggestion(wedding.value(), id) == 0) {
            throw SeatingProblems.notFound();
        }
    }

    private Optional<SuggestionRow> active(WeddingId wedding) {
        return suggestions.activeSuggestion(wedding.value());
    }

    private static DomainProblem inProgress(SuggestionRow running) {
        return new DomainProblem(ProblemType.SUGGESTION_IN_PROGRESS, "A seating suggestion is already running.",
                Map.of("suggestionId", running.id()));
    }

    private SuggestionView summaryView(SuggestionRow row, Instant now) {
        boolean stale = stale(row, now);
        return new SuggestionView(row, stale ? Status.FAILED : row.status(), stale ? "TIMED_OUT" : row.errorCode(),
                Optional.empty(), Map.of(), Map.of(), false);
    }

    private SuggestionView view(WeddingId wedding, SuggestionRow row, Instant now) {
        if (stale(row, now)) {
            return new SuggestionView(row, Status.FAILED, "TIMED_OUT", Optional.empty(), Map.of(), Map.of(), false);
        }
        if (row.result() == null) {
            return new SuggestionView(row, row.status(), row.errorCode(), Optional.empty(), Map.of(), Map.of(), false);
        }
        SuggestionDraft draft = json.readValue(row.result(), SuggestionDraft.class);
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        Map<UUID, Integer> numbers = new LinkedHashMap<>();
        tables.forEach(t -> numbers.put(t.id(), t.number()));
        draft.addedTables().forEach(t -> numbers.putIfAbsent(t.id(), t.number()));
        Map<UUID, UUID> current = new LinkedHashMap<>();
        seats.forEach(s -> current.put(s.guestId(), s.tableId()));
        boolean changed = row.status() == Status.READY
                && !SuggestionModels.revision(tables, seats).equals(row.baseRevision());
        return new SuggestionView(row, row.status(), row.errorCode(), Optional.of(draft), numbers, current, changed,
                draftNames(wedding, row, draft, tables, seats), names(wedding, row, draft, numbers));
    }

    /**
     * The resolver of the AI's stored text (owner, 2026-12-22: the notes were unreadable): each
     * guest reference reads as the guest's name, each household as its name, each table as its
     * number now ("Table 4"; an added table's draft number). Names are read here, for the couple,
     * and never stored in the draft or sent to the AI (D-102).
     */
    private java.util.function.BiFunction<String, Integer, String> names(WeddingId wedding, SuggestionRow row,
                                                                         SuggestionDraft draft,
                                                                         Map<UUID, Integer> numbers) {
        List<String> texts = new ArrayList<>();
        texts.add(row.summary());
        draft.tableNotes().forEach(n -> texts.add(n.note()));
        draft.unplaced().forEach(u -> texts.add(u.note()));
        draft.moves().forEach(m -> texts.add(m.note()));
        Set<GuestId> guestIds = new LinkedHashSet<>();
        Set<HouseholdId> householdIds = new LinkedHashSet<>();
        for (String text : texts) {
            NoteText.ids(text, NoteText.Kind.GUEST).forEach(g -> guestIds.add(GuestId.of(g)));
            NoteText.ids(text, NoteText.Kind.HOUSEHOLD).forEach(h -> householdIds.add(HouseholdId.of(h)));
        }
        Map<UUID, String> guestNames = new HashMap<>();
        if (!guestIds.isEmpty()) {
            guests.seatingGuests(wedding, guestIds).forEach((id, g) -> guestNames.put(id.value(),
                    g.lastName().map(last -> g.firstName() + " " + last).orElse(g.firstName())));
        }
        Map<UUID, String> householdNames = new HashMap<>();
        if (!householdIds.isEmpty()) {
            guests.householdNames(wedding, householdIds).forEach((id, name) -> householdNames.put(id.value(), name));
        }
        return (stored, max) -> NoteText.resolve(stored, kind -> switch (kind) {
            case GUEST -> guestNames::get;
            case HOUSEHOLD -> householdNames::get;
            case TABLE -> id -> numbers.containsKey(id) ? "Table " + numbers.get(id) : null;
        }, max);
    }

    /**
     * D-97, D-120: every table's name as the draft would leave it, computed with the same rule as a
     * table read (never stored): the plan's tables the draft keeps and the ones it adds, from the
     * seats after the apply (API.md §B9a "Modes", as the review shows them: {@code FILL_EMPTY} keeps
     * every current seat; {@code START_OVER} keeps only the seats that need attention or belong to
     * guests not attending; the draft's seats on top). A custom name stays as typed.
     */
    private Map<UUID, TableNames.Name> draftNames(WeddingId wedding, SuggestionRow row, SuggestionDraft draft,
                                                  List<TableRow> tables, List<AssignmentRow> seats) {
        Set<UUID> removed = new HashSet<>(draft.removedTableIds());
        Map<UUID, TableRow> rows = new LinkedHashMap<>();
        tables.stream().filter(t -> !removed.contains(t.id())).forEach(t -> rows.put(t.id(), t));
        draft.addedTables().forEach(t -> rows.putIfAbsent(t.id(), new TableRow(t.id(), t.number(), null,
                t.capacity(), t.shape(), t.posX(), t.posY(), 0, false, null, null, 0, 0)));
        Set<UUID> attending = row.mode() == SuggestionMode.START_OVER
                ? attendance.attendingGuestIds(wedding).stream().map(GuestId::value).collect(Collectors.toSet())
                : Set.of();
        Set<UUID> unseated = draft.moves().stream().filter(m -> m.toTableId() == null)
                .map(SuggestionDraft.Move::guestId).collect(Collectors.toSet());       // SEAT-23: declined
        Map<UUID, AssignmentRow> after = new LinkedHashMap<>();
        for (AssignmentRow s : seats) {
            boolean keep = switch (row.mode()) {
                case FILL_EMPTY -> true;
                case START_OVER -> s.needsAttention() || !attending.contains(s.guestId());
                case FIX_WARNINGS -> !unseated.contains(s.guestId());
            };
            if (keep) {
                after.put(s.guestId(), s);
            }
        }
        for (SuggestionDraft.Seat a : draft.assignments()) {
            TableRow t = rows.get(a.tableId());
            if (t != null) {
                after.put(a.guestId(), new AssignmentRow(a.guestId(), t.id(), t.number(), true, false, null, null));
            } else {
                after.remove(a.guestId());
            }
        }
        return naming.names(wedding, rows.values(), after.values(),
                guests.seatingGuests(wedding, after.keySet().stream().map(GuestId::of).toList()));
    }

    /** A crashed run never finishes: past {@code stale-after} it reads as FAILED / TIMED_OUT (and the next create marks it). */
    private boolean stale(SuggestionRow row, Instant now) {
        return (row.status() == Status.PENDING || row.status() == Status.RUNNING)
                && row.createdAt().isBefore(now.minus(staleAfter));
    }

    // ---- apply ------------------------------------------------------------------------------------

    /**
     * {@code applySeatingSuggestion} (CONCURRENCY §4d), one transaction in the D-29 order: L2
     * {@code FOR SHARE} on the involved households' invitations (ascending) and the answers; L4
     * {@code FOR SHARE} on the involved guests (ascending), whose households must still be the ones
     * read; L5a on the plan; L5b {@code FOR UPDATE} on the suggestion (two applies serialize, the
     * second sees APPLIED); L6 on every table (ascending id); then the seating state is read, its
     * revision compared, the draft re-validated by the checker against the current plan and rules,
     * and the seats written (L7). SEAT-4…7 hold as for single assignments: every capacity-raising
     * writer holds the table's L6, and the one-seat unique index backstops SEAT-4.
     */
    @RetryOnTransientDbError
    @Transactional
    public ApplyResult apply(WeddingId wedding, UUID id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        SuggestionRow unlocked = suggestions.suggestion(wedding.value(), id).orElseThrow(SeatingProblems::notFound);
        requireReady(unlocked);
        SuggestionDraft draft = json.readValue(unlocked.result(), SuggestionDraft.class);
        if (unlocked.mode() == SuggestionMode.FIX_WARNINGS) {
            return applyFix(wedding, id, ctx, draft);
        }
        boolean startOver = unlocked.mode() == SuggestionMode.START_OVER;
        Map<UUID, UUID> proposed = new LinkedHashMap<>();
        draft.assignments().forEach(s -> proposed.put(s.guestId(), s.tableId()));

        Set<GuestId> candidates = new LinkedHashSet<>();
        proposed.keySet().forEach(g -> candidates.add(GuestId.of(g)));
        if (startOver) {
            sql.assignments(wedding.value()).forEach(a -> candidates.add(GuestId.of(a.guestId())));
        }
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding, candidates);           // unlocked
        Map<GuestId, HouseholdId> householdOf = new LinkedHashMap<>();
        details.forEach((g, d) -> householdOf.put(g, d.householdId()));
        Map<GuestId, RsvpStatus> answers = householdOf.isEmpty() ? Map.of()
                : attendance.lockForSeating(wedding, new HashSet<>(householdOf.values()), householdOf.keySet()); // L2
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, householdOf.keySet());    // L4
        for (SeatRequirement r : locked.values()) {
            if (!r.household().equals(householdOf.get(r.guest()))) {
                throw new ConcurrentMoveDetected();
            }
        }
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                           // L5a
        SuggestionRow row = suggestions.lockSuggestion(wedding.value(), id)                        // L5b
                .orElseThrow(SeatingProblems::notFound);
        requireReady(row);
        sql.lockAllTables(wedding.value());                                                        // L6
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        boolean changed = !SuggestionModels.revision(tables, seats).equals(row.baseRevision());
        if (startOver && changed) {
            throw new DomainProblem(ProblemType.SUGGESTION_OUTDATED,
                    "The seating changed since this suggestion was made. Suggest again.");
        }

        Map<UUID, AssignmentRow> seatOf = new LinkedHashMap<>();
        seats.forEach(s -> seatOf.put(s.guestId(), s));
        Map<UUID, Boolean> movable = new LinkedHashMap<>();
        for (SeatRequirement r : locked.values()) {
            if (answers.getOrDefault(r.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                continue;
            }
            AssignmentRow seat = seatOf.get(r.guest().value());
            // D-111: a lone infant moves only where the draft puts it (with its family; withFamilies checks).
            if (seat == null || (startOver && !seat.needsAttention())
                    || (startOver && SuggestionModels.loneInfant(seat) && proposed.containsKey(seat.guestId()))) {
                movable.put(r.guest().value(), r.needsSeat());
            }
        }
        List<AssignmentRow> fixed = seats.stream().filter(s -> !movable.containsKey(s.guestId())).toList();
        List<UUID> unseat = seats.stream().map(AssignmentRow::guestId).filter(movable::containsKey).toList();
        Set<GuestId> fixedGuests = fixed.stream().map(a -> GuestId.of(a.guestId())).collect(Collectors.toSet());
        fixedGuests.removeAll(details.keySet());
        Map<GuestId, SeatingGuest> all = new LinkedHashMap<>(details);
        all.putAll(guests.seatingGuests(wedding, fixedGuests));
        List<SeatingSql.VenueItemRow> items = sql.venueItems(wedding.value());
        List<SeatingModel.Table> slots = slotsFor(draft, tables, items, TableService.tableLimit(plan));  // D-118 under L5a
        SeatingModel model = SuggestionModels.build(tables, items, all, movable, fixed,
                suggestions.rules(wedding.value()), suggestions.pins(wedding.value()), slots);
        Map<UUID, Integer> capacities = new LinkedHashMap<>();
        draft.capacityChanges().forEach(c -> capacities.put(c.tableId(), c.to()));
        SeatingChecker.Proposal proposal = new SeatingChecker.Proposal(proposed,
                slots.stream().map(SeatingModel.Table::id).toList(), capacities, new LinkedHashSet<>(draft.removedTableIds()));
        SeatingChecker.Outcome outcome = withFamilies(wedding, model, SeatingChecker.validate(model, proposal), fixed,
                all);

        // A lone infant the family rule kept out of the draft keeps its flagged seat (D-111), not none.
        List<UUID> unseatNow = unseat.stream().filter(g -> outcome.placed().containsKey(g)
                || !SuggestionModels.loneInfant(seatOf.get(g))).toList();
        suggestions.deleteAssignments(wedding.value(), unseatNow);                                 // L7
        TableWrites writes = writeTables(wedding, plan, model, outcome, tables, now);
        List<TableRow> removedTables = writes.removed();
        List<AddedTableResult> added = writes.added();
        List<SeatingTable> created = writes.created();
        List<RaisedCapacity> raised = writes.raised();
        for (Map.Entry<UUID, UUID> seat : outcome.placed().entrySet()) {
            try {
                sql.insertAssignment(Ids.newId(), wedding.value(), plan.id(), seat.getValue(), seat.getKey(),   // L7
                        movable.get(seat.getKey()), ctx.userId().value(), now);
            } catch (DuplicateKeyException e) {
                throw SeatingProblems.alreadySeated(seat.getKey());   // SEAT-4 backstop; can't happen under L6
            }
        }
        List<UUID> touched = new ArrayList<>(tables.stream().map(TableRow::id)
                .filter(t -> !outcome.removed().contains(t)).toList());
        created.forEach(t -> touched.add(t.id()));
        family.flagInfantsAt(wedding, touched);                                                    // D-111 flag, L6 held
        if (suggestions.markApplied(wedding.value(), id, ctx.userId().value(), now) == 0) {
            throw notReady(row.status());
        }
        Set<UUID> keptInPlace = new HashSet<>(unseat);
        keptInPlace.removeAll(unseatNow);
        List<SeatingChecker.Unplaced> skipped = outcome.unplaced().stream()
                .filter(u -> !keptInPlace.contains(u.guest())).toList();
        int unseated = (int) unseatNow.stream().filter(g -> !outcome.placed().containsKey(g)).count();
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()),
                AuditAction.SEATING_SUGGESTION_APPLIED, Optional.of(new TargetRef("SEATING_SUGGESTION", id)),
                new AuditDetails(Map.of("planId", plan.id()), Map.of("seated", outcome.placed().size(),
                        "skipped", skipped.size(), "unseated", unseated,
                        "tablesAdded", added.size(), "tablesRemoved", removedTables.size(),
                        "capacitiesRaised", raised.size()))));
        List<SeatChange> seatChanges = new ArrayList<>();
        for (UUID guest : unseatNow) {
            UUID to = outcome.placed().get(guest);
            UUID from = seatOf.get(guest).tableId();
            if (!from.equals(to)) {
                seatChanges.add(new SeatChange(guest, from, to));
            }
        }
        outcome.placed().forEach((guest, to) -> {
            if (!seatOf.containsKey(guest)) {
                seatChanges.add(new SeatChange(guest, null, to));
            }
        });
        int tablesAfter = tables.size() - removedTables.size() + added.size();
        List<SeatingChecker.Unplaced> skippedInHall = skipped.stream()                       // D-118
                .map(u -> new SeatingChecker.Unplaced(u.guest(), u.reason().inHall(plan.maxTables(), tablesAfter)))
                .toList();
        return new ApplyResult(id, outcome.placed().size(), unseated, skippedInHall, changed, added,
                removedTables, raised, seatChanges);
    }

    /** The table changes an apply wrote (D-115). */
    private record TableWrites(List<TableRow> removed, List<AddedTableResult> added, List<SeatingTable> created,
                               List<RaisedCapacity> raised) {
    }

    /**
     * D-115: the outcome's table changes, under the L6 locks of every table the caller took
     * (CONCURRENCY §4d): the removed tables are deleted (they are empty), the added ones created with
     * the draft's ids, and the raised capacities written (each table's version bumped).
     */
    private TableWrites writeTables(WeddingId wedding, PlanRow plan, SeatingModel model, SeatingChecker.Outcome outcome,
                                    List<TableRow> tables, Instant now) {
        List<TableRow> removedTables = tables.stream().filter(t -> outcome.removed().contains(t.id())).toList();
        if (suggestions.deleteEmptyTables(wedding.value(), outcome.removed()) != removedTables.size()) {
            throw new ConcurrentMoveDetected();     // can't happen under L6; retried, never a 500 (#100 review)
        }
        List<AddedTableResult> added = new ArrayList<>();
        List<SeatingTable> created = new ArrayList<>();
        for (SeatingModel.Table slot : outcome.added()) {
            int capacity = outcome.capacityOf(model, slot.id());
            created.add(SeatingTable.create(slot.id(), wedding.value(), plan.id(), slot.number(),
                    new TableFields(null, capacity, slot.shape(), slot.x(), slot.y(), false, 0), now));
            added.add(new AddedTableResult(slot.id(), slot.number(), capacity, slot.shape(), slot.x(), slot.y()));
        }
        tableRepository.saveAllAndFlush(created);                                                  // new L6 rows
        List<RaisedCapacity> raised = new ArrayList<>();
        for (SeatingChecker.CapacityChange c : outcome.raised()) {
            Optional<Long> version = Optional.empty();
            if (model.table(c.table()) != null) {
                version = suggestions.raiseCapacity(wedding.value(), c.table(), c.from(), c.to(), now);
                if (version.isEmpty()) {
                    throw new ConcurrentMoveDetected(); // can't happen under L6; retried, never a 500 (#100 review)
                }
            }
            raised.add(new RaisedCapacity(c.table(), c.from(), c.to(), version));
        }
        return new TableWrites(removedTables, added, created, raised);
    }

    /**
     * SEAT-23, {@code applySeatingSuggestion} for a "Fix warnings" draft (API.md §B9a, CONCURRENCY
     * §4d): the same locks in the same order as any apply (L2 and L4 on the moved and unseated
     * guests, L5a, L5b, L6 on every table). It moves seated guests and unseats declined ones, so,
     * like {@code START_OVER}, it is refused with 409 {@code suggestion-outdated} when the tables or
     * seats changed since the draft. The checker re-validates the moves against the current rules
     * and attendance; a move that no longer holds is skipped and the guest keeps the current seat
     * (never left without one). The table changes (added tables, raised capacities) are written as
     * for any draft; the result lists every seat changed, for an undo (D-110).
     */
    private ApplyResult applyFix(WeddingId wedding, UUID id, WeddingContext ctx, SuggestionDraft draft) {
        Set<GuestId> candidates = new LinkedHashSet<>();
        draft.moves().forEach(m -> candidates.add(GuestId.of(m.guestId())));
        Map<GuestId, SeatingGuest> details = guests.seatingGuests(wedding, candidates);           // unlocked
        Map<GuestId, HouseholdId> householdOf = new LinkedHashMap<>();
        details.forEach((g, d) -> householdOf.put(g, d.householdId()));
        Map<GuestId, RsvpStatus> answers = householdOf.isEmpty() ? Map.of()
                : attendance.lockForSeating(wedding, new HashSet<>(householdOf.values()), householdOf.keySet()); // L2
        Map<GuestId, SeatRequirement> locked = guests.lockSeatRequirements(wedding, householdOf.keySet());    // L4
        for (SeatRequirement r : locked.values()) {
            if (!r.household().equals(householdOf.get(r.guest()))) {
                throw new ConcurrentMoveDetected();
            }
        }
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                           // L5a
        SuggestionRow row = suggestions.lockSuggestion(wedding.value(), id)                        // L5b
                .orElseThrow(SeatingProblems::notFound);
        requireReady(row);
        sql.lockAllTables(wedding.value());                                                        // L6
        List<TableRow> tables = sql.tables(wedding.value());
        List<AssignmentRow> seats = sql.assignments(wedding.value());
        if (!SuggestionModels.revision(tables, seats).equals(row.baseRevision())) {
            throw new DomainProblem(ProblemType.SUGGESTION_OUTDATED,
                    "The seating changed since this suggestion was made. Suggest again.");
        }
        Map<UUID, AssignmentRow> seatOf = new LinkedHashMap<>();
        seats.forEach(s -> seatOf.put(s.guestId(), s));
        List<UUID> unseat = new ArrayList<>();
        Map<UUID, UUID> proposed = new LinkedHashMap<>();
        Map<UUID, Boolean> movable = new LinkedHashMap<>();
        Map<UUID, UUID> current = new LinkedHashMap<>();
        List<SeatingChecker.Unplaced> skipped = new ArrayList<>();
        for (SuggestionDraft.Move m : draft.moves()) {
            AssignmentRow seat = seatOf.get(m.guestId());
            if (seat == null || !seat.tableId().equals(m.fromTableId())) {
                skipped.add(new SeatingChecker.Unplaced(m.guestId(), UnplacedReason.NOT_PLACEABLE));
            } else if (m.toTableId() == null) {
                if (seat.needsAttention() && SeatingSql.DECLINED.equals(seat.attentionReason())) {
                    unseat.add(m.guestId());
                } else {
                    skipped.add(new SeatingChecker.Unplaced(m.guestId(), UnplacedReason.NOT_PLACEABLE));
                }
            } else {
                SeatRequirement r = locked.get(GuestId.of(m.guestId()));
                if (r == null || answers.getOrDefault(r.guest(), RsvpStatus.NO_ANSWER) != RsvpStatus.ATTENDING) {
                    skipped.add(new SeatingChecker.Unplaced(m.guestId(), UnplacedReason.NOT_PLACEABLE));
                } else {
                    proposed.put(m.guestId(), m.toTableId());
                    movable.put(m.guestId(), r.needsSeat());
                    current.put(m.guestId(), seat.tableId());
                }
            }
        }
        Set<UUID> movers = new HashSet<>(movable.keySet());
        Set<UUID> unseatSet = new HashSet<>(unseat);
        // The guests the draft's warnings concern stay movable at their seats (the checker's fixing
        // rules, a raise of a table over capacity, need them); only the movers' seats are written.
        Set<UUID> warnedTables = new HashSet<>();
        Set<UUID> warnedGuests = new HashSet<>();
        draft.warnings().forEach(w -> {
            if (w.kind() == SuggestionDraft.WarningKind.OVER_CAPACITY) {
                warnedTables.add(w.tableId());
            } else if (w.kind() == SuggestionDraft.WarningKind.INFANT_WITHOUT_FAMILY) {
                warnedGuests.add(w.guestId());
            }
        });
        for (AssignmentRow s : seats) {
            if (!movers.contains(s.guestId()) && !unseatSet.contains(s.guestId())
                    && (warnedTables.contains(s.tableId()) || warnedGuests.contains(s.guestId()))) {
                proposed.put(s.guestId(), s.tableId());
                movable.put(s.guestId(), s.takesSeat());
                current.put(s.guestId(), s.tableId());
            }
        }
        List<AssignmentRow> fixed = seats.stream()
                .filter(s -> !movable.containsKey(s.guestId()) && !unseatSet.contains(s.guestId())).toList();
        Set<GuestId> others = seats.stream().map(a -> GuestId.of(a.guestId())).collect(Collectors.toSet());
        others.removeAll(details.keySet());
        Map<GuestId, SeatingGuest> all = new LinkedHashMap<>(details);
        all.putAll(guests.seatingGuests(wedding, others));
        List<SeatingSql.VenueItemRow> items = sql.venueItems(wedding.value());
        List<SeatingModel.Table> slots = slotsFor(draft, tables, items, TableService.tableLimit(plan));  // D-118 under L5a
        SeatingModel model = SuggestionModels.build(tables, items, all, movable, fixed,
                suggestions.rules(wedding.value()), suggestions.pins(wedding.value()), slots, List.of(), current);
        Map<UUID, Integer> capacities = new LinkedHashMap<>();
        draft.capacityChanges().forEach(c -> capacities.put(c.tableId(), c.to()));
        SeatingChecker.Proposal proposal = new SeatingChecker.Proposal(proposed,
                slots.stream().map(SeatingModel.Table::id).toList(), capacities, Set.of());
        SeatingChecker.Outcome outcome = withFamilies(wedding, model, SeatingChecker.validate(model, proposal), fixed,
                all);
        outcome.unplaced().stream().filter(u -> movers.contains(u.guest()))
                .forEach(skipped::add);                         // a move that no longer holds: the guest stays

        List<UUID> moved = outcome.placed().keySet().stream()
                .filter(g -> !outcome.placed().get(g).equals(current.get(g))).toList();
        List<UUID> delete = new ArrayList<>(unseat);
        delete.addAll(moved);
        suggestions.deleteAssignments(wedding.value(), delete);                                   // L7
        TableWrites writes = writeTables(wedding, plan, model, outcome, tables, now);
        for (UUID guest : moved) {
            try {
                sql.insertAssignment(Ids.newId(), wedding.value(), plan.id(), outcome.placed().get(guest), guest,   // L7
                        movable.get(guest), ctx.userId().value(), now);
            } catch (DuplicateKeyException e) {
                throw SeatingProblems.alreadySeated(guest);           // SEAT-4 backstop; can't happen under L6
            }
        }
        List<UUID> touched = new ArrayList<>(tables.stream().map(TableRow::id).toList());
        writes.created().forEach(t -> touched.add(t.id()));
        family.flagInfantsAt(wedding, touched);                                                    // D-111 flag, L6 held
        if (suggestions.markApplied(wedding.value(), id, ctx.userId().value(), now) == 0) {
            throw notReady(row.status());
        }
        audit.record(new AuditEntry(Optional.of(wedding), new Actor.User(ctx.userId()),
                AuditAction.SEATING_SUGGESTION_APPLIED, Optional.of(new TargetRef("SEATING_SUGGESTION", id)),
                new AuditDetails(Map.of("planId", plan.id()), Map.of("seated", moved.size(),
                        "skipped", skipped.size(), "unseated", unseat.size(),
                        "tablesAdded", writes.added().size(), "tablesRemoved", 0,
                        "capacitiesRaised", writes.raised().size()))));
        List<SeatChange> seatChanges = new ArrayList<>();
        unseat.forEach(g -> seatChanges.add(new SeatChange(g, seatOf.get(g).tableId(), null)));
        moved.forEach(g -> seatChanges.add(new SeatChange(g, current.get(g), outcome.placed().get(g))));
        return new ApplyResult(id, moved.size(), unseat.size(), skipped, false, writes.added(), List.of(),
                writes.raised(), seatChanges);
    }

    /**
     * D-115: the draft's added tables as the slots apply may open, under L5a and every table's L6:
     * each keeps its number unless a table took it meanwhile (then the smallest free one, D-98), and
     * its floor-map cell unless a table or venue item covers it now (then the next free cell, D-99;
     * #100 review), and no more of them than the venue's table limit leaves room for now
     * ({@code limit}: the hall's limit, D-118, else {@link TableService#MAX_TABLES}); the rest are
     * left out, so their guests are skipped
     * ({@code TABLE_GONE}).
     */
    static List<SeatingModel.Table> slotsFor(SuggestionDraft draft, List<TableRow> tables,
                                             List<SeatingSql.VenueItemRow> items, int limit) {
        int room = Math.max(0, limit - tables.size());
        Set<Integer> used = new HashSet<>(tables.stream().map(TableRow::number).toList());
        List<FloorSpots.Box> occupied = new ArrayList<>();
        tables.forEach(t -> occupied.add(FloorSpots.Box.table(t.posX(), t.posY())));
        items.forEach(i -> occupied.add(new FloorSpots.Box(i.posX(), i.posY(), i.width(), i.height(), i.rotation())));
        List<SeatingModel.Table> out = new ArrayList<>();
        for (SuggestionDraft.AddedTable t : draft.addedTables()) {
            if (out.size() >= room) {
                break;
            }
            int number = used.contains(t.number()) ? TableNumbers.free(used, 1).getFirst() : t.number();
            used.add(number);
            FloorSpots.Box cell = FloorSpots.Box.table(t.posX(), t.posY());
            if (!FloorSpots.isFree(occupied, cell)) {
                List<FloorSpots.Spot> spot = FloorSpots.free(occupied, 1);
                if (!spot.isEmpty()) {
                    cell = FloorSpots.Box.table(spot.getFirst().x(), spot.getFirst().y());
                }
            }
            occupied.add(cell);
            // D-120: the draft's final size (5 and up in steps of 5), kept within the table's range.
            int capacity = Math.clamp(t.capacity(), SeatingTable.CAPACITY_MIN, SeatingTable.CAPACITY_MAX);
            out.add(new SeatingModel.Table(t.id(), number, capacity, t.shape(), cell.x(), cell.y(), false));
        }
        return out;
    }

    /**
     * D-111 (PRD SEAT-24, CONCURRENCY §2a): the checker keeps a household at one table, but an infant
     * may still be placed where no non-infant member of its household sits (its family not
     * attending, or a household too big for one table). Such infants are left out with
     * {@code RULE_CONFLICT}, judged against the seats after the apply (the fixed ones plus the
     * placed ones); the outcome's table changes are settled again without them (D-115). Runs under
     * L6 on every table.
     */
    private SeatingChecker.Outcome withFamilies(WeddingId wedding, SeatingModel model, SeatingChecker.Outcome outcome,
                                                List<AssignmentRow> fixed, Map<GuestId, SeatingGuest> details) {
        Map<GuestId, UUID> after = new LinkedHashMap<>();
        fixed.forEach(a -> after.put(GuestId.of(a.guestId()), a.tableId()));
        outcome.placed().forEach((g, t) -> after.put(GuestId.of(g), t));
        Set<HouseholdId> households = outcome.placed().keySet().stream()
                .map(g -> details.get(GuestId.of(g)))
                .filter(d -> d != null && d.ageGroup() == AgeGroup.INFANT)
                .map(SeatingGuest::householdId)
                .collect(Collectors.toSet());
        if (households.isEmpty()) {
            return outcome;
        }
        Map<HouseholdId, List<FamilyMember>> families = family.families(wedding, households);
        Map<UUID, UnplacedReason> dropped = new LinkedHashMap<>();
        for (Map.Entry<UUID, UUID> seat : outcome.placed().entrySet()) {
            SeatingGuest d = details.get(GuestId.of(seat.getKey()));
            if (d == null || d.ageGroup() != AgeGroup.INFANT) {
                continue;
            }
            List<FamilyMember> members = families.getOrDefault(d.householdId(), List.of());
            if (!FamilySeating.infantMaySitAt(members, after, seat.getValue())) {
                dropped.put(seat.getKey(), UnplacedReason.RULE_CONFLICT);
            }
        }
        return outcome.without(model, dropped);
    }

    private static void requireReady(SuggestionRow row) {
        if (row.status() != Status.READY) {
            throw notReady(row.status());
        }
    }

    private static DomainProblem notReady(Status status) {
        return new DomainProblem(ProblemType.SUGGESTION_NOT_READY, "This suggestion can't be applied.",
                Map.of("suggestionStatus", status.name()));
    }
}
