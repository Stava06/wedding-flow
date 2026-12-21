package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.ai.SeatingAdvisor;
import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql;
import com.weddingflow.seating.internal.persistence.SuggestionSql.PinRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql.RuleRow;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * The couple's inputs to the AI seating suggestion (D-104; API.md §B9a): TOGETHER/APART rules and
 * pins, which the checker enforces as hard rules, and the free-text instructions, which only the
 * AI reads. Rules and pins have no edit: delete and create again. A subject must belong to the
 * wedding (else 404); a rule or pin whose subject was deleted since stays listed with
 * {@code label: null} until the couple deletes it, and is ignored by the suggestion.
 */
@Service
public class SeatingPreferencesService {

    /** Per plan (400 LIMIT_REACHED). */
    public static final int MAX_RULES = 100;
    public static final int MAX_PINS = 100;

    private final WeddingAccess access;
    private final SuggestionSql suggestions;
    private final SeatingSql sql;
    private final GuestSeating guests;
    private final SeatingAdvisor advisor;
    private final Clock clock;

    SeatingPreferencesService(WeddingAccess access, SuggestionSql suggestions, SeatingSql sql, GuestSeating guests,
                              SeatingAdvisor advisor, Clock clock) {
        this.access = access;
        this.suggestions = suggestions;
        this.sql = sql;
        this.guests = guests;
        this.advisor = advisor;
        this.clock = clock;
    }

    /** @param label the subject's display name for the couple's UI, or {@code null} when it is gone */
    public record SubjectView(SubjectType type, UUID id, String label) {
    }

    public record RuleView(UUID id, RuleKind kind, SubjectView a, SubjectView b, Instant createdAt) {
    }

    public record PinView(UUID id, SubjectView subject, UUID tableId, Integer tableNumber, UUID venueItemId,
                          VenueItemRow venueItem, Instant createdAt) {
    }

    public record PreferencesView(String instructions, long planVersion, List<RuleView> rules, List<PinView> pins,
                                  boolean aiSuggestionsAvailable) {
    }

    public record SubjectRef(SubjectType type, UUID id) {
    }

    @Transactional(readOnly = true)
    public PreferencesView get(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return view(wedding);
    }

    /** {@code updateSeatingPreferences}: the instructions, versioned with the plan (CONCURRENCY §10). */
    @RetryOnTransientDbError
    @Transactional
    public PreferencesView updateInstructions(WeddingId wedding, String instructions, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        PlanRow plan = sql.ensurePlanRow(wedding.value(), Ids.newId(), now);
        SeatingProblems.requireVersion(version, plan.version());
        if (!java.util.Objects.equals(instructions, suggestions.instructions(wedding.value()).orElse(null))
                && suggestions.updateInstructions(wedding.value(), instructions, version, now) == 0) {
            SeatingProblems.requireVersion(version, sql.plan(wedding.value()).orElseThrow().version());   // raced
        }
        return view(wedding);
    }

    @RetryOnTransientDbError
    @Transactional
    public RuleView createRule(WeddingId wedding, RuleKind kind, SubjectRef a, SubjectRef b) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requireSubject(wedding, a);
        requireSubject(wedding, b);
        SubjectRef first = order(a, b) <= 0 ? a : b;      // V14's canonical pair order
        SubjectRef second = first == a ? b : a;
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                   // L5a: the cap is exact
        if (suggestions.ruleCount(wedding.value()) >= MAX_RULES) {
            throw SeatingProblems.limitReached("rules", MAX_RULES);
        }
        UUID id = Ids.newId();
        try {
            suggestions.insertRule(id, wedding.value(), plan.id(), kind, first.type(), first.id(), second.type(),
                    second.id(), ctx.userId().value(), now);
        } catch (DuplicateKeyException e) {
            throw new DomainProblem(ProblemType.SEATING_RULE_EXISTS, "These guests already have a rule.");
        }
        return rules(wedding, suggestions.rule(wedding.value(), id).stream().toList()).getFirst();
    }

    @RetryOnTransientDbError
    @Transactional
    public void deleteRule(WeddingId wedding, UUID rule) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (suggestions.deleteRule(wedding.value(), rule) == 0) {
            throw SeatingProblems.notFound();
        }
    }

    @RetryOnTransientDbError
    @Transactional
    public PinView createPin(WeddingId wedding, SubjectRef subject, UUID table, UUID venueItem) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requireSubject(wedding, subject);
        if (table != null && sql.table(wedding.value(), table).isEmpty()
                || venueItem != null && sql.venueItem(wedding.value(), venueItem).isEmpty()) {
            throw SeatingProblems.notFound();
        }
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                   // L5a: the cap is exact
        if (suggestions.pinCount(wedding.value()) >= MAX_PINS) {
            throw SeatingProblems.limitReached("pins", MAX_PINS);
        }
        UUID id = Ids.newId();
        try {
            suggestions.insertPin(id, wedding.value(), plan.id(), subject.type(), subject.id(), table, venueItem,
                    ctx.userId().value(), now);
        } catch (DuplicateKeyException e) {
            throw new DomainProblem(ProblemType.SEATING_RULE_EXISTS, "These guests already have a pin.");
        } catch (DataIntegrityViolationException e) {
            throw SeatingProblems.notFound();                // the table or item was deleted meanwhile (FK)
        }
        return pins(wedding, suggestions.pin(wedding.value(), id).stream().toList()).getFirst();
    }

    @RetryOnTransientDbError
    @Transactional
    public void deletePin(WeddingId wedding, UUID pin) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (suggestions.deletePin(wedding.value(), pin) == 0) {
            throw SeatingProblems.notFound();
        }
    }

    // ---- helpers --------------------------------------------------------------------------------

    private PreferencesView view(WeddingId wedding) {
        Optional<PlanRow> plan = sql.plan(wedding.value());
        return new PreferencesView(suggestions.instructions(wedding.value()).orElse(null),
                plan.map(PlanRow::version).orElse(0L), rules(wedding, suggestions.rules(wedding.value())),
                pins(wedding, suggestions.pins(wedding.value())), advisor.available());
    }

    private void requireSubject(WeddingId wedding, SubjectRef subject) {
        if (label(wedding, Set.of(subject)).get(subject) == null) {
            throw SeatingProblems.notFound();
        }
    }

    private List<RuleView> rules(WeddingId wedding, List<RuleRow> rows) {
        Set<SubjectRef> subjects = new HashSet<>();
        rows.forEach(r -> {
            subjects.add(new SubjectRef(r.aType(), r.aId()));
            subjects.add(new SubjectRef(r.bType(), r.bId()));
        });
        Map<SubjectRef, String> labels = label(wedding, subjects);
        return rows.stream().map(r -> new RuleView(r.id(), r.kind(),
                subject(new SubjectRef(r.aType(), r.aId()), labels), subject(new SubjectRef(r.bType(), r.bId()), labels),
                r.createdAt())).toList();
    }

    private List<PinView> pins(WeddingId wedding, List<PinRow> rows) {
        Set<SubjectRef> subjects = new HashSet<>();
        rows.forEach(p -> subjects.add(new SubjectRef(p.subjectType(), p.subjectId())));
        Map<SubjectRef, String> labels = label(wedding, subjects);
        Map<UUID, Integer> numbers = new HashMap<>();
        sql.tables(wedding.value()).forEach((TableRow t) -> numbers.put(t.id(), t.number()));
        Map<UUID, VenueItemRow> items = new HashMap<>();
        sql.venueItems(wedding.value()).forEach(i -> items.put(i.id(), i));
        return rows.stream().map(p -> new PinView(p.id(), subject(new SubjectRef(p.subjectType(), p.subjectId()), labels),
                p.tableId(), p.tableId() == null ? null : numbers.get(p.tableId()), p.venueItemId(),
                p.venueItemId() == null ? null : items.get(p.venueItemId()), p.createdAt())).toList();
    }

    private static SubjectView subject(SubjectRef ref, Map<SubjectRef, String> labels) {
        return new SubjectView(ref.type(), ref.id(), labels.get(ref));
    }

    /** The subjects' display names; a subject that isn't the wedding's (or is gone) has none. */
    private Map<SubjectRef, String> label(WeddingId wedding, Set<SubjectRef> subjects) {
        Map<SubjectRef, String> labels = new HashMap<>();
        List<GuestId> guestIds = subjects.stream().filter(s -> s.type() == SubjectType.GUEST)
                .map(s -> GuestId.of(s.id())).toList();
        if (!guestIds.isEmpty()) {
            Map<GuestId, SeatingGuest> found = guests.seatingGuests(wedding, guestIds);
            found.forEach((id, g) -> labels.put(new SubjectRef(SubjectType.GUEST, id.value()),
                    g.lastName().map(last -> g.firstName() + " " + last).orElse(g.firstName())));
        }
        List<HouseholdId> households = subjects.stream().filter(s -> s.type() == SubjectType.HOUSEHOLD)
                .map(s -> HouseholdId.of(s.id())).toList();
        if (!households.isEmpty()) {
            guests.householdNames(wedding, households).forEach((id, name) ->
                    labels.put(new SubjectRef(SubjectType.HOUSEHOLD, id.value()), name));
        }
        List<UUID> tags = subjects.stream().filter(s -> s.type() == SubjectType.TAG).map(SubjectRef::id).toList();
        if (!tags.isEmpty()) {
            guests.tagNames(wedding, tags).forEach((id, name) -> labels.put(new SubjectRef(SubjectType.TAG, id), name));
        }
        return labels;
    }

    private static int order(SubjectRef a, SubjectRef b) {
        int byType = a.type().name().compareTo(b.type().name());
        // PostgreSQL orders uuids byte by byte, like their hex text; UUID.compareTo compares signed longs.
        return byType != 0 ? byType : a.id().toString().compareTo(b.id().toString());
    }

    /** Request validation shared with the controller: two different subjects. */
    public static void checkPair(SubjectRef a, SubjectRef b) {
        if (a != null && a.equals(b)) {
            throw FieldErrors.single("/b", FieldErrorCode.DUPLICATE_VALUE, "A rule needs two different subjects.");
        }
    }
}
