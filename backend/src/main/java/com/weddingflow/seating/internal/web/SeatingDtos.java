package com.weddingflow.seating.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.app.GroupSeatingService.GroupResult;
import com.weddingflow.seating.internal.app.HouseholdSeatingService.HouseholdSeatingResult;
import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.SeatingPlanService.AttentionView;
import com.weddingflow.seating.internal.app.SeatingPlanService.GuestView;
import com.weddingflow.seating.internal.app.SeatingPlanService.PlanSettings;
import com.weddingflow.seating.internal.app.SeatingPlanService.PlanView;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.app.SeatingResetService.ResetResult;
import com.weddingflow.seating.internal.app.SeatingResetService.RestoreResult;
import com.weddingflow.seating.internal.app.SeatingResetService.SkipReason;
import com.weddingflow.seating.internal.app.TableService.NumberView;
import com.weddingflow.seating.internal.app.TableSuggestionService.Suggestion;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.domain.TableOrdering.ReadingDirection;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.RemovedSeat;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;

/** Request and response bodies of API.md §B9. */
final class SeatingDtos {

    private SeatingDtos() {
    }

    /**
     * Why a seat needs attention: {@code DECLINED} (seated, then declined, D-15) or
     * {@code INFANT_WITHOUT_FAMILY} (an infant with no attending non-infant member of its household
     * at its table, D-111 amendment). One per seat; {@code DECLINED} wins.
     */
    enum AttentionReason { DECLINED, INFANT_WITHOUT_FAMILY }

    @Schema(name = "SeatingPlan")
    record SeatingPlanResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "null until the first table, venue item or settings change (SEAT-1)") UUID planId,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30",
                    description = "The default table size (D-95); 10 before the plan exists")
            int defaultTableCapacity,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, minimum = "1", maximum = "150",
                    description = "The hall's table limit (D-118); null when none is set (the plan cap of 150 holds)")
            Integer maxTables,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The plan's version, for updateSeatingPlan; 0 before the plan exists")
            long planVersion,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "By number (D-98)")
            List<SeatingTableResponse> tables,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Attending or seated guests, plus the members without an answer of a household with "
                            + "an attending guest (D-100: shown, not placeable); unseated declined guests are left out")
            List<SeatingGuestResponse> guests,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Fixed items of the hall (D-99)")
            List<VenueItemResponse> venueItems) {

        static SeatingPlanResponse of(PlanView plan) {
            return new SeatingPlanResponse(plan.settings().planId().orElse(null),
                    plan.settings().defaultTableCapacity(), plan.settings().maxTables().orElse(null),
                    plan.settings().version(),
                    plan.tables().stream().map(SeatingTableResponse::of).toList(),
                    plan.guests().stream().map(SeatingGuestResponse::of).toList(),
                    plan.venueItems().stream().map(VenueItemResponse::of).toList());
        }
    }

    @Schema(name = "SeatingPlanSettings")
    record SeatingPlanSettingsResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, format = "uuid") UUID planId,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") int defaultTableCapacity,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, minimum = "1", maximum = "150",
                    description = "The hall's table limit (D-118); null when none is set")
            Integer maxTables,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static SeatingPlanSettingsResponse of(PlanSettings settings) {
            return new SeatingPlanSettingsResponse(settings.planId().orElseThrow(), settings.defaultTableCapacity(),
                    settings.maxTables().orElse(null), settings.version());
        }
    }

    @Schema(name = "UpdateSeatingPlanRequest")
    record UpdateSeatingPlanRequest(
            @Schema(minimum = "1", maximum = "30") Integer defaultTableCapacity,
            @Schema(types = {"integer", "null"}, minimum = "1", maximum = "150",
                    description = "The hall's table limit (D-118): at most this many tables. null removes it. "
                            + "Can't be below the plan's current table count (409 hall-table-limit-below-tables)")
            Integer maxTables,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The plan's version (planVersion); 0 before the plan exists") long version) {
    }

    @Schema(name = "SeatingTable")
    record SeatingTableResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "9999",
                    description = "Unique per plan; the table's identity on the chart (D-98)") int number,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The effective name: the custom one, or the automatic one (D-97)") String name,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "CUSTOM: typed by the couple. GROUPS: after the groups seated there (nameGroups). "
                            + "NUMBER: nobody seated and no group; name is \"Table <number>\", which the SPA localizes")
            TableNames.Source nameSource,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Group labels in display order when nameSource is GROUPS, else empty; "
                            + "name joins them as \"A\", \"A & B\" or \"A, B +N\"") List<String> nameGroups,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0", maximum = "359",
                    description = "Degrees clockwise about the shape's centre (D-108); posX/posY stay the unrotated "
                            + "top-left corner. The SPA draws ROUND tables unrotated") int rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The couple's table (D-99); at most one")
            boolean coupleTable,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Seat-taking guests at the table, flagged ones included (SEAT-5, D-15, D-19)")
            int seatsTaken,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<AssignmentResponse> assignments) {

        static SeatingTableResponse of(TableView view) {
            TableRow t = view.table();
            TableNames.Name name = view.name();
            return new SeatingTableResponse(t.id(), t.number(), name.display(), name.source(), name.groups(),
                    t.capacity(), t.shape(), t.posX(), t.posY(), t.rotation(), t.coupleTable(), t.seatsTaken(), t.version(),
                    view.assignments().stream().map(AssignmentResponse::of).toList());
        }
    }

    @Schema(name = "SeatingTableList")
    record SeatingTableListResponse(@Schema(requiredMode = RequiredMode.REQUIRED) List<SeatingTableResponse> tables) {

        static SeatingTableListResponse of(List<TableView> views) {
            return new SeatingTableListResponse(views.stream().map(SeatingTableResponse::of).toList());
        }
    }

    @Schema(name = "InventoryRow")
    record InventoryRowRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "150") Integer count,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") Integer capacity,
            @Schema(defaultValue = "ROUND") TableShape shape) {
    }

    @Schema(name = "CreateTablesRequest")
    record CreateTablesRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–10 rows of count × capacity × shape (D-95)")
            List<InventoryRowRequest> rows) {
    }

    @Schema(name = "DeleteEmptyTablesRequest")
    record DeleteEmptyTablesRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–150 distinct ids; all must be empty")
            List<UUID> tableIds) {
    }

    @Schema(name = "CreateTablesFromHouseholdsRequest")
    record CreateTablesFromHouseholdsRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "1–100 distinct households")
            List<UUID> householdIds,
            @Schema(minimum = "1", maximum = "30", description = "Default: the plan's defaultTableCapacity")
            Integer capacity,
            @Schema(defaultValue = "ROUND") TableShape shape) {
    }

    @Schema(name = "CreateTablesFromTagRequest")
    record CreateTablesFromTagRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tagId,
            @Schema(minimum = "1", maximum = "30", description = "Default: the plan's defaultTableCapacity")
            Integer capacity,
            @Schema(defaultValue = "ROUND") TableShape shape) {
    }

    @Schema(name = "GroupTablesResult")
    record GroupTablesResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The new tables, by number")
            List<SeatingTableResponse> tables,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<UUID> seatedGuestIds,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Group members without an attending answer")
            int skippedNotAttending,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Group members who already had a seat")
            int skippedAlreadySeated,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Infants left out because no one from their household is seated with them (D-111)")
            int skippedInfantsWithoutFamily) {

        static GroupTablesResponse of(GroupResult result) {
            return new GroupTablesResponse(result.tables().stream().map(SeatingTableResponse::of).toList(),
                    result.seatedGuestIds(), result.skippedNotAttending(), result.skippedAlreadySeated(),
                    result.skippedInfantsWithoutFamily());
        }
    }

    @Schema(name = "RenumberTablesRequest")
    record RenumberTablesRequest(
            @Schema(defaultValue = "LTR", description = "Within a row: LTR left to right, RTL right to left. "
                    + "The map is never mirrored; the SPA sends RTL for Hebrew") ReadingDirection readingDirection,
            @Schema(minimum = "0", maximum = "10000", defaultValue = "100",
                    description = "Canvas units: a table more than this below its row's first table starts a new row")
            Integer rowTolerance) {
    }

    @Schema(name = "TableNumber")
    record TableNumberResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                               @Schema(requiredMode = RequiredMode.REQUIRED) int number,
                               @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static TableNumberResponse of(NumberView view) {
            return new TableNumberResponse(view.id(), view.number(), view.version());
        }
    }

    @Schema(name = "TableNumberList")
    record TableNumberListResponse(@Schema(requiredMode = RequiredMode.REQUIRED) List<TableNumberResponse> tables) {
    }

    @Schema(name = "TableSuggestion")
    record TableSuggestionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) int tableCapacity,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Seat-taking guests attending (D-19)")
            int attendingGuests,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Seat-taking guests without an answer yet")
            int awaitingGuests,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "attending + awaiting")
            int expectedGuests,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "ceil(expectedGuests / tableCapacity)")
            int suggestedTables,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "ceil(attendingGuests / tableCapacity)")
            int suggestedTablesForAttending,
            @Schema(requiredMode = RequiredMode.REQUIRED) int existingTables,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The sum of the tables' capacities")
            int existingSeats,
            @Schema(requiredMode = RequiredMode.REQUIRED) int seatsTaken,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "ceil(max(0, expectedGuests - existingSeats) / tableCapacity)")
            int additionalTablesNeeded) {

        static TableSuggestionResponse of(Suggestion s) {
            return new TableSuggestionResponse(s.tableCapacity(), s.attendingGuests(), s.awaitingGuests(),
                    s.expectedGuests(), s.suggestedTables(), s.suggestedTablesForAttending(), s.existingTables(),
                    s.existingSeats(), s.seatsTaken(), s.additionalTablesNeeded());
        }
    }

    @Schema(name = "VenueItem")
    record VenueItemResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) VenueItemKind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String label,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "10", maximum = "5000") int width,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "10", maximum = "5000") int height,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0", maximum = "359",
                    description = "Degrees clockwise about the item's centre (D-108); posX/posY stay the unrotated "
                            + "top-left corner") int rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static VenueItemResponse of(VenueItemRow i) {
            return new VenueItemResponse(i.id(), i.kind(), i.label(), i.posX(), i.posY(), i.width(), i.height(),
                    i.rotation(), i.version());
        }
    }

    @Schema(name = "CreateVenueItemRequest")
    record CreateVenueItemRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED) VenueItemKind kind,
            @Schema(maxLength = 50, description = "Optional; blank means none") String label,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posY,
            @Schema(minimum = "10", maximum = "5000", description = "Default per kind") Integer width,
            @Schema(minimum = "10", maximum = "5000", description = "Default per kind") Integer height,
            @Schema(minimum = "0", maximum = "359", defaultValue = "0", description = "Degrees clockwise (D-108)")
            Integer rotation) {
    }

    @Schema(name = "UpdateVenueItemRequest")
    record UpdateVenueItemRequest(
            VenueItemKind kind,
            @Schema(maxLength = 50, types = {"string", "null"}, description = "null clears it") String label,
            @Schema(minimum = "-100000", maximum = "100000") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000") Integer posY,
            @Schema(minimum = "10", maximum = "5000") Integer width,
            @Schema(minimum = "10", maximum = "5000") Integer height,
            @Schema(minimum = "0", maximum = "359", description = "Degrees clockwise (D-108)") Integer rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "Assignment")
    record AssignmentResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The table's number (D-98)") int tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Counts toward the table's capacity (an infant only with needsSeat, D-19)")
            boolean takesSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Seated, then declined (D-15; unassign to resolve), or an infant seated "
                            + "without family (D-111; seat a parent there or move the infant to its family)")
            boolean needsAttention,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "DECLINED or INFANT_WITHOUT_FAMILY while needsAttention, else null")
            String attentionReason,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant attentionSince) {

        static AssignmentResponse of(AssignmentRow a) {
            return new AssignmentResponse(a.guestId(), a.tableId(), a.tableNumber(), a.takesSeat(), a.needsAttention(),
                    a.attentionReason(), a.attentionSince());
        }
    }

    @Schema(name = "SeatingGuest")
    record SeatingGuestResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String lastName,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID householdId,
            @Schema(requiredMode = RequiredMode.REQUIRED) String householdName,
            @Schema(requiredMode = RequiredMode.REQUIRED) AgeGroup ageGroup,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean needsSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED) RsvpStatus rsvpStatus,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid") UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, format = "int32",
                    description = "The seat's table number (D-98)") Integer tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TagRefResponse> tags,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "D-106: the member who brought this plus-one, else null") UUID broughtByGuestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-106: the bringer's full name, shown as \"<name> +1\"") String broughtByName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116/D-121: whose guest; null = not set") GuestSide side,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "D-116/D-121: the effective relation: the built-in one, or the relation type's "
                            + "category; null = not set") RelationCategory relation,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"object", "null"},
                    description = "D-116/D-121: the couple's own relation type, if any; the colour legend groups by "
                            + "it before the relation") RelationTypeRefResponse relationType) {

        static SeatingGuestResponse of(GuestView view) {
            SeatingGuest g = view.guest();
            UUID typeId = g.relations().relationTypeId();
            RelationTypeRefResponse type = typeId == null ? null
                    : view.relationTypeName().map(name -> new RelationTypeRefResponse(typeId, name)).orElse(null);
            return new SeatingGuestResponse(g.id().value(), g.firstName(), g.lastName().orElse(null),
                    g.householdId().value(), g.householdName(), g.ageGroup(), g.needsSeat(), view.rsvpStatus(),
                    view.tableId().orElse(null), view.tableNumber().orElse(null),
                    g.tags().stream().map(t -> new TagRefResponse(t.id(), t.name())).toList(),
                    g.broughtBy().map(b -> b.value()).orElse(null), g.broughtByName().orElse(null),
                    g.relations().side(), g.relations().relation(), type);
        }
    }

    @Schema(name = "RelationTypeRef", description = "D-116: one of the couple's own relation types")
    record RelationTypeRefResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                                   @Schema(requiredMode = RequiredMode.REQUIRED) String name) {
    }

    @Schema(name = "TagRef")
    record TagRefResponse(@Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
                          @Schema(requiredMode = RequiredMode.REQUIRED) String name) {
    }

    @Schema(name = "PersonName", description = "G-8: the SPA formats it (order, bidi isolation)")
    record PersonName(@Schema(requiredMode = RequiredMode.REQUIRED) String firstName,
                      @Schema(requiredMode = RequiredMode.REQUIRED, nullable = true) String lastName) {
    }

    @Schema(name = "AttentionItem")
    record AttentionItemResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED) AttentionReason reason,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant since,
            @Schema(requiredMode = RequiredMode.REQUIRED) PersonName guestName,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The table's effective name (D-97)")
            String tableName,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "D-98") int tableNumber,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "How tableName was made (D-97), as on SeatingTable, so the SPA can show it in "
                            + "the user's language") TableNames.Source tableNameSource,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "GROUPS: the group names tableName joins, as on SeatingTable")
            List<String> tableNameGroups) {

        static AttentionItemResponse of(AttentionView view) {
            AssignmentRow a = view.assignment();
            return new AttentionItemResponse(a.guestId(), a.tableId(), AttentionReason.valueOf(a.attentionReason()),
                    a.attentionSince(), new PersonName(view.guest().firstName(),
                            view.guest().lastName().orElse(null)), view.tableName().display(), view.tableNumber(),
                    view.tableName().source(), view.tableName().groups());
        }
    }

    @Schema(name = "CreateTableRequest")
    record CreateTableRequest(
            @Schema(minLength = 1, maxLength = 50, types = {"string", "null"},
                    description = "A custom name; absent or null = automatic (D-97). Names need not be unique")
            String name,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") Integer capacity,
            @Schema(defaultValue = "ROUND") TableShape shape,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posY,
            @Schema(minimum = "1", maximum = "9999",
                    description = "Absent = the smallest free number; taken → 409 table-number-taken (D-98)")
            Integer number,
            @Schema(defaultValue = "false", description = "The couple's table (D-99); at most one per plan")
            Boolean coupleTable,
            @Schema(minimum = "0", maximum = "359", defaultValue = "0", description = "Degrees clockwise (D-108)")
            Integer rotation) {
    }

    @Schema(name = "UpdateTableRequest")
    record UpdateTableRequest(
            @Schema(minLength = 1, maxLength = 50, types = {"string", "null"},
                    description = "A custom name; null resets it to automatic (D-97)") String name,
            @Schema(minimum = "1", maximum = "9999", description = "Taken → 409 table-number-taken (D-98)")
            Integer number,
            @Schema(minimum = "1", maximum = "30",
                    description = "Below the seat-taking guests at the table → 409 capacity-below-assigned (SEAT-8)")
            Integer capacity,
            TableShape shape,
            @Schema(minimum = "-100000", maximum = "100000") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000") Integer posY,
            @Schema(description = "Another table already flagged → 409 couple-table-exists (D-99)") Boolean coupleTable,
            @Schema(minimum = "0", maximum = "359", description = "Degrees clockwise (D-108)") Integer rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "AssignSeatRequest")
    record AssignSeatRequest(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
                             @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId) {
    }

    @Schema(name = "MoveSeatRequest")
    record MoveSeatRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The destination table") UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The table the client saw the guest at; else 409 seat-changed") UUID fromTableId) {
    }

    // ---- D-123: a household moves as one ----------------------------------------------------------

    @Schema(name = "HouseholdSeatMember", description = "A member to move, and the table the client saw it at")
    record HouseholdSeatMember(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "The member's table as the client saw it; null: unseated. Else 409 seat-changed")
            UUID fromTableId) {
    }

    @Schema(name = "SeatHouseholdRequest")
    record SeatHouseholdRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The destination table") UUID tableId,
            @Schema(description = "Move only these members (\"Move only some…\", and the undo). Omitted: every "
                    + "attending member of the household; waiting and declined members stay where they are")
            List<HouseholdSeatMember> guests) {
    }

    @Schema(name = "HouseholdSeatMove")
    record HouseholdSeatMove(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "Where the guest sat before; null: was unseated") UUID fromTableId) {
    }

    @Schema(name = "SeatHouseholdResponse")
    record SeatHouseholdResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Everyone who moved, the household's infants who followed included (D-111). "
                            + "Empty when everyone was already at the table")
            List<HouseholdSeatMove> moved,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Members left where they are because their answer isn't attending (D-100)")
            int skippedNotAttending,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Infants left where they are because no one from their household sits at the "
                            + "table (D-111)")
            int skippedInfantsWithoutFamily) {

        static SeatHouseholdResponse of(HouseholdSeatingResult result) {
            return new SeatHouseholdResponse(result.tableId(),
                    result.moved().stream().map(m -> new HouseholdSeatMove(m.guestId(), m.fromTable())).toList(),
                    result.skippedNotAttending(), result.skippedInfantsWithoutFamily());
        }
    }

    // ---- D-110: resets and their undo ------------------------------------------------------------

    @Schema(name = "ResetSeatingRequest")
    record ResetSeatingRequest(
            @Schema(defaultValue = "false",
                    description = "false: unseat everyone; tables, names, numbers and positions stay. true: also "
                            + "delete every table. Venue items always stay") Boolean deleteTables) {
    }

    @Schema(name = "ResetSeatingByTagRequest")
    record ResetSeatingByTagRequest(@Schema(requiredMode = RequiredMode.REQUIRED) UUID tagId) {
    }

    @Schema(name = "SeatRef", description = "A guest and a table")
    record SeatRef(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
                   @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId) {

        static SeatRef of(RemovedSeat seat) {
            return new SeatRef(seat.guestId(), seat.tableId());
        }
    }

    @Schema(name = "TableDefinition",
            description = "Everything needed to re-create a table (D-110). In a restore, id is the client's key "
                    + "for the new table (the deleted table's old id), which seats in the same request may name")
    record TableDefinition(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "9999") Integer number,
            @Schema(requiredMode = RequiredMode.REQUIRED, minLength = 1, maxLength = 50, types = {"string", "null"},
                    description = "The custom name, or null for an automatic one (D-97)") String name,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") Integer capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "-100000", maximum = "100000") Integer posX,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "-100000", maximum = "100000") Integer posY,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "0", maximum = "359",
                    description = "Degrees clockwise (D-108)") Integer rotation,
            @Schema(requiredMode = RequiredMode.REQUIRED) Boolean coupleTable,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "The tag the table was created from (D-96); one that is gone is dropped")
            UUID groupTagId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"integer", "null"}, minimum = "1", maximum = "999",
                    description = "Its index when the tag's group was split; needs groupTagId") Integer groupIndex) {

        static TableDefinition of(TableRow t) {
            return new TableDefinition(t.id(), t.number(), t.customName(), t.capacity(), t.shape(), t.posX(),
                    t.posY(), t.rotation(), t.coupleTable(), t.groupTagId(), t.groupIndex());
        }
    }

    @Schema(name = "SeatingResetResult")
    record SeatingResetResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) int guestsUnseated,
            @Schema(requiredMode = RequiredMode.REQUIRED) int tablesDeleted,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The seats removed, as they were: what restoreSeating takes to undo the reset")
            List<SeatRef> unseated,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "The deleted tables, by number (empty unless deleteTables)")
            List<TableDefinition> deletedTables) {

        static SeatingResetResponse of(ResetResult result) {
            return new SeatingResetResponse(result.unseated().size(), result.deletedTables().size(),
                    result.unseated().stream().map(SeatRef::of).toList(),
                    result.deletedTables().stream().map(TableDefinition::of).toList());
        }
    }

    @Schema(name = "RestoreSeatingRequest")
    record RestoreSeatingRequest(
            @Schema(description = "0–150 tables to re-create, distinct ids and numbers") List<TableDefinition> tables,
            @Schema(description = "0–3,000 seats, one per guest; tableId is an existing table or one of tables[].id")
            List<SeatRef> assignments) {
    }

    @Schema(name = "CreatedTableRef")
    record CreatedTableRef(@Schema(requiredMode = RequiredMode.REQUIRED, description = "The request's tables[].id")
                           UUID ref,
                           @Schema(requiredMode = RequiredMode.REQUIRED, description = "The new table's id") UUID id) {
    }

    @Schema(name = "SkippedSeat")
    record SkippedSeat(@Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
                       @Schema(requiredMode = RequiredMode.REQUIRED) SkipReason reason) {
    }

    @Schema(name = "RenumberedTable")
    record RenumberedTable(@Schema(requiredMode = RequiredMode.REQUIRED) UUID ref,
                           @Schema(requiredMode = RequiredMode.REQUIRED) int requested,
                           @Schema(requiredMode = RequiredMode.REQUIRED) int number) {
    }

    @Schema(name = "RestoreSeatingResult")
    record RestoreSeatingResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The re-created tables, by number")
            List<SeatingTableResponse> tables,
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Each re-created table's new id")
            List<CreatedTableRef> tableIds,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Guests seated where the request said (including those already there)")
            List<UUID> seatedGuestIds,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Seats not restored: the guest is gone, seated elsewhere or not attending, or the "
                            + "table is gone or full") List<SkippedSeat> skipped,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Re-created tables whose number was taken meanwhile and got the smallest free one")
            List<RenumberedTable> renumbered,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "A re-created couple's table lost its flag: the plan has one again (D-99)")
            boolean coupleTableDropped) {

        static RestoreSeatingResponse of(RestoreResult r) {
            return new RestoreSeatingResponse(r.tables().stream().map(SeatingTableResponse::of).toList(),
                    r.tableIds().stream().map(c -> new CreatedTableRef(c.ref(), c.id())).toList(),
                    r.seatedGuestIds(),
                    r.skipped().stream().map(k -> new SkippedSeat(k.guestId(), k.reason())).toList(),
                    r.renumbered().stream().map(n -> new RenumberedTable(n.ref(), n.requested(), n.number())).toList(),
                    r.coupleTableDropped());
        }
    }
}
