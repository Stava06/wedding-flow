package com.weddingflow.seating.internal.web;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.seating.internal.ai.SuggestionPrompt;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.PinView;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.PreferencesView;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.RuleView;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.SubjectRef;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.SubjectView;
import com.weddingflow.seating.internal.app.SeatingSuggestionService.ApplyResult;
import com.weddingflow.seating.internal.app.SeatingSuggestionService.SuggestionList;
import com.weddingflow.seating.internal.app.SeatingSuggestionService.SuggestionView;
import com.weddingflow.seating.internal.app.SuggestionDraft;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker.RaiseReason;
import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;
import com.weddingflow.seating.internal.domain.suggest.UnplacedReason;
import com.weddingflow.seating.internal.domain.suggest.WarningFix;

/** Request and response bodies of the AI seating suggestion endpoints (API.md §B9a; SEAT-18…23). */
final class SuggestionDtos {

    private SuggestionDtos() {
    }

    // ---- preferences: instructions, rules, pins -----------------------------------------------------

    @Schema(name = "SeatingSubject", description = "A guest, a household or a tag (D-104)")
    record SubjectResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectType type,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "The display name; null when the subject was deleted (the rule then does nothing)")
            String label) {

        static SubjectResponse of(SubjectView s) {
            return new SubjectResponse(s.type(), s.id(), s.label());
        }
    }

    @Schema(name = "SeatingRule")
    record SeatingRuleResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) RuleKind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectResponse a,
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectResponse b,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt) {

        static SeatingRuleResponse of(RuleView r) {
            return new SeatingRuleResponse(r.id(), r.kind(), SubjectResponse.of(r.a()), SubjectResponse.of(r.b()),
                    r.createdAt());
        }
    }

    @Schema(name = "SeatingPin", description = "Exactly one of tableId and venueItemId is set")
    record SeatingPinResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectResponse subject,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}) Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) UUID venueItemId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) VenueItemKind venueItemKind,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String venueItemLabel,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt) {

        static SeatingPinResponse of(PinView p) {
            return new SeatingPinResponse(p.id(), SubjectResponse.of(p.subject()), p.tableId(), p.tableNumber(),
                    p.venueItemId(), p.venueItem() == null ? null : p.venueItem().kind(),
                    p.venueItem() == null ? null : p.venueItem().label(), p.createdAt());
        }
    }

    @Schema(name = "SeatingPreferences")
    record SeatingPreferencesResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, maxLength = 2000,
                    description = "Free-text instructions for the AI only (D-104); never enforced as a rule")
            String instructions,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The plan's version; send it back with updateSeatingPreferences") long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<SeatingRuleResponse> rules,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<SeatingPinResponse> pins,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "False when the server has no Claude API key: hide the Suggest button")
            boolean aiSuggestionsAvailable) {

        static SeatingPreferencesResponse of(PreferencesView v) {
            return new SeatingPreferencesResponse(v.instructions(), v.planVersion(),
                    v.rules().stream().map(SeatingRuleResponse::of).toList(),
                    v.pins().stream().map(SeatingPinResponse::of).toList(), v.aiSuggestionsAvailable());
        }
    }

    @Schema(name = "UpdateSeatingPreferencesRequest")
    record UpdateSeatingPreferencesRequest(
            @Schema(types = {"string", "null"}, maxLength = 2000,
                    description = "Line feeds allowed; blank or null clears it. Don't put personal details here: "
                            + "it is sent to the AI provider (D-102).") String instructions,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The plan's version; 0 before the plan exists") long version) {
    }

    @Schema(name = "SeatingSubjectRef")
    record SubjectRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectType type,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id) {

        SubjectRef ref() {
            return new SubjectRef(type, id);
        }
    }

    @Schema(name = "CreateSeatingRuleRequest")
    record CreateSeatingRuleRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) RuleKind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectRequest a,
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectRequest b) {
    }

    @Schema(name = "CreateSeatingPinRequest", description = "Give exactly one of tableId and venueItemId")
    record CreateSeatingPinRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) SubjectRequest subject,
            UUID tableId,
            UUID venueItemId) {
    }

    // ---- suggestions --------------------------------------------------------------------------------

    @Schema(name = "CreateSeatingSuggestionRequest")
    record CreateSeatingSuggestionRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "FILL_EMPTY seats only unseated attending guests around the current seats; "
                            + "START_OVER proposes a new plan, keeping needs-attention seats (D-103); FIX_WARNINGS "
                            + "fixes the plan's warnings with the fewest changes (SEAT-23)")
            SuggestionMode mode) {
    }

    @Schema(name = "SeatingSuggestionSeat")
    record SuggestedSeatResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"},
                    description = "Null when the table was deleted since") Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "Where the guest sits now; null when unseated") UUID currentTableId) {
    }

    @Schema(name = "SeatingSuggestionUnplaced")
    record UnplacedResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UnplacedReason reason,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, maxLength = 300,
                    description = "The AI's reason, when it left the guest out itself") String note) {
    }

    @Schema(name = "SeatingSuggestionTableNote")
    record TableNoteResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}) Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 300) String note) {
    }

    @Schema(name = "SeatingSuggestionAddedTable",
            description = "D-115: a table the draft adds, automatically named; D-120: sized to fit its guests (the "
                    + "smallest step of 5 that holds them, at least 5, never above the plan's default size unless "
                    + "raised, then also in capacityChanges) and shaped as the AI set it (ROUND unless the couple "
                    + "asked otherwise). Its tableId becomes the real table's id on apply")
    record AddedTableResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The number it gets on apply, unless "
                    + "another table took it meanwhile") int number,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Automatic (D-97), from the draft's guests")
            String name,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"GROUPS", "NUMBER"}) String nameSource,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<String> nameGroups,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30",
                    description = "Its final size, after any raise") int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY) {
    }

    @Schema(name = "SeatingSuggestionTableName",
            description = "D-120: a table's name as the draft would leave it: an automatic name (D-97) computed "
                    + "from the seats after the apply, the same way a table read computes it; a custom name as typed")
    record TableNameResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "A plan table the draft keeps, or an added one")
            UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableNames.Source nameSource,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Group labels in display order when nameSource is GROUPS, else empty")
            List<String> nameGroups) {
    }

    @Schema(name = "SeatingSuggestionCapacityChange",
            description = "D-115: a raised capacity, never lowered, at most 30, only as many seats as the draft uses")
    record CapacityChangeResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "A plan table or an added one") UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"},
                    description = "Null when the table was deleted since") Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED) int from,
            @Schema(requiredMode = RequiredMode.REQUIRED) int to,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "FRIENDS_TABLE: a table from a tag, or households that share a tag; "
                            + "HOUSEHOLD_TOGETHER: keeps a whole household with another household; OVER_CAPACITY "
                            + "(FIX_WARNINGS): the table was over capacity and keeps its guests (at most the seats it "
                            + "held)")
            RaiseReason reason) {
    }

    @Schema(name = "SeatingSuggestionMove",
            description = "SEAT-23 (FIX_WARNINGS): a seat the draft changes. toTableId null unseats the guest")
    record MoveResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID fromTableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"},
                    description = "Null when the table was deleted since") Integer fromTableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "Null: the guest is unseated (declined)") UUID toTableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}) Integer toTableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "OVER_CAPACITY: off a table over capacity; WITH_FAMILY: to the household's table "
                            + "(an infant seated without family); DECLINED: unseated, the guest declined")
            WarningFix.MoveReason reason,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, maxLength = 300,
                    description = "The AI's one-line reason, when it gave one") String note) {
    }

    @Schema(name = "SeatingSuggestionWarning",
            description = "SEAT-23 (FIX_WARNINGS): a warning of the plan when the draft was made")
    record WarningResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) SuggestionDraft.WarningKind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"},
                    description = "Null when the table was deleted since") Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "The flagged guest; null for OVER_CAPACITY") UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The table's seat-taking guests then") int seats,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The table's capacity then") int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Whether the draft fixes it") boolean fixed) {
    }

    @Schema(name = "SeatingSuggestion",
            description = "PENDING → RUNNING → READY | FAILED; READY → APPLIED. The draft fields are set for READY "
                    + "and APPLIED only; poll getSeatingSuggestion every 2–3 s while PENDING or RUNNING.")
    record SeatingSuggestionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    allowableValues = {"PENDING", "RUNNING", "READY", "FAILED", "APPLIED"}) String status,
            @Schema(requiredMode = RequiredMode.REQUIRED) SuggestionMode mode,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "Set when FAILED; PROBLEM_TYPES.md §6a lists the codes") String errorCode,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, maxLength = 1000)
            String summary,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "READY only: tables or seats changed since the draft was made") boolean planChanged,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<SuggestedSeatResponse> assignments,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<UnplacedResponse> unplaced,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TableNoteResponse> tableNotes,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Guests the rule checker removed from the AI's proposal or seated itself")
            int repaired,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-115: tables the draft adds; assignments may point at them")
            List<AddedTableResponse> addedTables,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "D-115: empty tables the draft removes (never named, pinned or the couple's)")
            List<UUID> removedTableIds,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-115: capacities the draft raises")
            List<CapacityChangeResponse> capacityChanges,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-120: every table's name after the "
                    + "apply (the plan's tables the draft keeps and the added ones)")
            List<TableNameResponse> tableNames,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "SEAT-23: FIX_WARNINGS only, every seat the "
                    + "draft changes with why (assignments then hold the moved guests' new seats); else empty")
            List<MoveResponse> moves,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "SEAT-23: FIX_WARNINGS only, the plan's "
                    + "warnings when the draft was made and whether it fixes each; else empty")
            List<WarningResponse> warnings,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant finishedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant appliedAt) {

        static SeatingSuggestionResponse of(SuggestionView v) {
            SuggestionDraft draft = v.draft().orElse(null);
            List<SuggestedSeatResponse> seats = draft == null ? List.of() : draft.assignments().stream()
                    .map(s -> new SuggestedSeatResponse(s.guestId(), s.tableId(), v.tableNumbers().get(s.tableId()),
                            v.currentTables().get(s.guestId())))
                    .toList();
            List<UnplacedResponse> unplaced = draft == null ? List.of() : draft.unplaced().stream()
                    .map(u -> new UnplacedResponse(u.guestId(), u.reason(),
                            v.text().apply(u.note(), SuggestionPrompt.NOTE_MAX))).toList();
            List<TableNoteResponse> notes = draft == null ? List.of() : draft.tableNotes().stream()
                    .map(n -> new TableNoteResponse(n.tableId(), v.tableNumbers().get(n.tableId()),
                            v.text().apply(n.note(), SuggestionPrompt.NOTE_MAX)))
                    .toList();
            Map<UUID, Integer> raisedTo = new HashMap<>();
            if (draft != null) {
                draft.capacityChanges().forEach(c -> raisedTo.put(c.tableId(), c.to()));
            }
            List<AddedTableResponse> added = draft == null ? List.of() : draft.addedTables().stream()
                    .map(t -> {
                        TableNames.Name name = v.tableNames().getOrDefault(t.id(),
                                new TableNames.Name("Table " + t.number(), TableNames.Source.NUMBER, List.of()));
                        return new AddedTableResponse(t.id(), t.number(), name.display(), name.source().name(),
                                name.groups(), raisedTo.getOrDefault(t.id(), t.capacity()), t.shape(), t.posX(),
                                t.posY());
                    }).toList();
            List<CapacityChangeResponse> raised = draft == null ? List.of() : draft.capacityChanges().stream()
                    .map(c -> new CapacityChangeResponse(c.tableId(), v.tableNumbers().get(c.tableId()), c.from(),
                            c.to(), c.reason()))
                    .toList();
            List<TableNameResponse> names = draft == null ? List.of() : v.tableNames().entrySet().stream()
                    .sorted(java.util.Comparator.comparing((Map.Entry<UUID, TableNames.Name> e) ->
                            v.tableNumbers().getOrDefault(e.getKey(), Integer.MAX_VALUE)).thenComparing(Map.Entry::getKey))
                    .map(e -> new TableNameResponse(e.getKey(), e.getValue().display(), e.getValue().source(),
                            e.getValue().groups()))
                    .toList();
            List<MoveResponse> moves = draft == null ? List.of() : draft.moves().stream()
                    .map(m -> new MoveResponse(m.guestId(), m.fromTableId(), v.tableNumbers().get(m.fromTableId()),
                            m.toTableId(), m.toTableId() == null ? null : v.tableNumbers().get(m.toTableId()),
                            m.reason(), v.text().apply(m.note(), SuggestionPrompt.NOTE_MAX)))
                    .toList();
            List<WarningResponse> warnings = draft == null ? List.of() : draft.warnings().stream()
                    .map(w -> new WarningResponse(w.kind(), w.tableId(), v.tableNumbers().get(w.tableId()),
                            w.guestId(), w.seats(), w.capacity(), w.fixed()))
                    .toList();
            return new SeatingSuggestionResponse(v.row().id(), v.status().name(), v.row().mode(), v.errorCode(),
                    v.text().apply(v.row().summary(), SuggestionPrompt.SUMMARY_MAX), v.planChanged(), seats, unplaced,
                    notes, draft == null ? 0 : draft.repaired(),
                    added, draft == null ? List.of() : draft.removedTableIds(), raised, names, moves, warnings,
                    v.row().createdAt(), v.row().finishedAt(), v.row().appliedAt());
        }
    }

    @Schema(name = "SeatingSuggestionSummary")
    record SuggestionSummaryResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    allowableValues = {"PENDING", "RUNNING", "READY", "FAILED", "APPLIED"}) String status,
            @Schema(requiredMode = RequiredMode.REQUIRED) SuggestionMode mode,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String errorCode,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant finishedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant appliedAt) {
    }

    @Schema(name = "SeatingSuggestionList")
    record SeatingSuggestionListResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean aiSuggestionsAvailable,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Newest first, at most 10")
            List<SuggestionSummaryResponse> items) {

        static SeatingSuggestionListResponse of(SuggestionList list) {
            return new SeatingSuggestionListResponse(list.available(), list.items().stream()
                    .map(v -> new SuggestionSummaryResponse(v.row().id(), v.status().name(), v.row().mode(),
                            v.errorCode(), v.row().createdAt(), v.row().finishedAt(), v.row().appliedAt()))
                    .toList());
        }
    }

    @Schema(name = "SeatingSuggestionSkipped")
    record SkippedResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UnplacedReason reason) {
    }

    @Schema(name = "AppliedSeatingSuggestionTable",
            description = "D-115: a table the apply created (automatically named), where it was placed")
    record AppliedAddedTableResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The draft's tableId") UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED) int number,
            @Schema(requiredMode = RequiredMode.REQUIRED) int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The draft's position, or the next free cell if a table or venue item covers it "
                            + "now") int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY) {
    }

    @Schema(name = "AppliedSeatingSuggestionSeatChange",
            description = "A seat the apply changed, for an undo (D-110): seated (fromTableId null), moved, or "
                    + "unseated (toTableId null)")
    record SeatChangeResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) UUID fromTableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) UUID toTableId) {
    }

    @Schema(name = "AppliedSeatingSuggestionRemovedTable",
            description = "D-115: a table the apply deleted, as it was (enough to create it again)")
    record RemovedTableResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) int number,
            @Schema(requiredMode = RequiredMode.REQUIRED) int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY,
            @Schema(requiredMode = RequiredMode.REQUIRED) int rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) UUID groupTagId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}) Integer groupIndex) {
    }

    @Schema(name = "AppliedSeatingSuggestionCapacityChange")
    record AppliedCapacityChangeResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED) int from,
            @Schema(requiredMode = RequiredMode.REQUIRED) int to,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, format = "int64",
                    description = "The table's version after the raise (an undo sends it); null for a table the "
                            + "apply created") Long version) {
    }

    @Schema(name = "AppliedSeatingSuggestion")
    record AppliedSuggestionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID suggestionId,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Seats written") int seated,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "START_OVER: seats removed and not given back; FIX_WARNINGS: declined guests "
                            + "unseated") int unseated,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Draft seats that no longer hold under the current plan, and why")
            List<SkippedResponse> skipped,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean planChanged,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-115: tables created")
            List<AppliedAddedTableResponse> addedTables,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-115: tables deleted")
            List<RemovedTableResponse> removedTables,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-115: capacities raised")
            List<AppliedCapacityChangeResponse> capacityChanges,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Every seat the apply changed, for an undo (D-110)")
            List<SeatChangeResponse> seatChanges) {

        static AppliedSuggestionResponse of(ApplyResult r) {
            return new AppliedSuggestionResponse(r.suggestionId(), r.seated(), r.unseated(),
                    r.skipped().stream().map(s -> new SkippedResponse(s.guest(), s.reason())).toList(),
                    r.planChanged(),
                    r.addedTables().stream().map(t -> new AppliedAddedTableResponse(t.tableId(), t.number(),
                            t.capacity(), t.shape(), t.posX(), t.posY())).toList(),
                    r.removedTables().stream().map(t -> new RemovedTableResponse(t.id(), t.number(), t.capacity(),
                            t.shape(), t.posX(), t.posY(), t.rotation(), t.groupTagId(), t.groupIndex())).toList(),
                    r.capacityChanges().stream().map(c -> new AppliedCapacityChangeResponse(c.tableId(), c.from(),
                            c.to(), c.version().orElse(null))).toList(),
                    r.seatChanges().stream().map(c -> new SeatChangeResponse(c.guestId(), c.fromTableId(),
                            c.toTableId())).toList());
        }
    }
}
