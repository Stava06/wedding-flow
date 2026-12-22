package com.weddingflow.seating.internal.web;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.seating.internal.app.AssignmentService;
import com.weddingflow.seating.internal.app.GroupSeatingService;
import com.weddingflow.seating.internal.app.HouseholdSeatingService;
import com.weddingflow.seating.internal.app.HouseholdSeatingService.Expected;
import com.weddingflow.seating.internal.app.SeatingPlanService;
import com.weddingflow.seating.internal.app.SeatingPlanService.MaxTablesChange;
import com.weddingflow.seating.internal.app.SeatingResetService;
import com.weddingflow.seating.internal.app.SeatingResetService.RestoreSeat;
import com.weddingflow.seating.internal.app.SeatingResetService.RestoreTable;
import com.weddingflow.seating.internal.app.TableService;
import com.weddingflow.seating.internal.app.TableSuggestionService;
import com.weddingflow.seating.internal.app.VenueItemService;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.domain.TableOrdering;
import com.weddingflow.seating.internal.domain.TableOrdering.ReadingDirection;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemFields;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateTablesFromHouseholdsRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateTablesFromTagRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateTablesRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateVenueItemRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.DeleteEmptyTablesRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.GroupTablesResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.InventoryRowRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.RenumberTablesRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.ResetSeatingByTagRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.ResetSeatingRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.RestoreSeatingRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.RestoreSeatingResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatRef;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingResetResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.TableDefinition;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingPlanSettingsResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingTableListResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.TableNumberListResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.TableNumberResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.TableSuggestionResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.UpdateSeatingPlanRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.UpdateVenueItemRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.VenueItemResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.AssignSeatRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.AssignmentResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.AttentionItemResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateTableRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.MoveSeatRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.HouseholdSeatMember;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatHouseholdRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatHouseholdResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingPlanResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingTableResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.UpdateTableRequest;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Seating (API.md §B9; SEAT-1…9, SEAT-11…17, SEAT-25…27, D-15, D-19, D-29, D-95…D-99, D-110). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/seating")
@Tag(name = "seating")
class SeatingController {

    private static final int MAX_INVENTORY_ROWS = 10;
    private static final int MAX_GROUP_HOUSEHOLDS = 100;
    private static final int MAX_HOUSEHOLD_MEMBERS = 100;

    private final SeatingPlanService plans;
    private final TableService tables;
    private final AssignmentService assignments;
    private final GroupSeatingService groups;
    private final HouseholdSeatingService households;
    private final TableSuggestionService suggestions;
    private final VenueItemService venueItems;
    private final SeatingResetService resets;
    private final MergePatchReader patches;

    SeatingController(SeatingPlanService plans, TableService tables, AssignmentService assignments,
                      GroupSeatingService groups, HouseholdSeatingService households,
                      TableSuggestionService suggestions, VenueItemService venueItems,
                      SeatingResetService resets, MergePatchReader patches) {
        this.plans = plans;
        this.tables = tables;
        this.assignments = assignments;
        this.groups = groups;
        this.households = households;
        this.suggestions = suggestions;
        this.venueItems = venueItems;
        this.resets = resets;
        this.patches = patches;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getSeatingPlan",
            summary = "The seating canvas: tables with their assignments, and the attending or seated guests",
            description = "Polled every 10–15 s while the seating view is open (SEAT-9).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    SeatingPlanResponse getSeatingPlan(@PathVariable UUID weddingId) {
        return SeatingPlanResponse.of(plans.plan(WeddingId.of(weddingId)));
    }

    @GetMapping(path = "/attention", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listSeatingAttention",
            summary = "Seats that need attention, oldest first: guests who declined after being seated (D-15; "
                    + "unassign to resolve) and infants seated without family (D-111; seat a parent there or "
                    + "move the infant)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<AttentionItemResponse> listSeatingAttention(@PathVariable UUID weddingId) {
        return plans.attention(WeddingId.of(weddingId)).stream().map(AttentionItemResponse::of).toList();
    }

    @PostMapping(path = "/tables", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createTable", summary = "Add a table (the plan is created with the first one)",
            description = "Without a name the table is named automatically (D-97); without a number it gets the "
                    + "smallest free one (D-98).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TABLE_NUMBER_TAKEN, ProblemType.COUPLE_TABLE_EXISTS, ProblemType.HALL_TABLE_LIMIT_REACHED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<SeatingTableResponse> createTable(@PathVariable UUID weddingId,
                                                     @RequestBody CreateTableRequest request) {
        if (request.number() != null) {
            FieldErrors errors = new FieldErrors();
            TableFields.checkNumber(request.number(), "/number", errors);
            errors.throwIfAny();
        }
        TableFields fields = TableFields.of(request.name(), request.capacity(),
                request.shape() == null ? TableShape.ROUND : request.shape(),
                request.posX() == null ? 0 : request.posX(), request.posY() == null ? 0 : request.posY(),
                Boolean.TRUE.equals(request.coupleTable()), request.rotation() == null ? 0 : request.rotation());
        SeatingTableResponse created = SeatingTableResponse.of(tables.create(WeddingId.of(weddingId), fields,
                request.number()));
        return ResponseEntity.created(location(weddingId, "tables", created.id())).body(created);
    }

    @PatchMapping(path = "/tables/{tableId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateTable", summary = "Edit a table (JSON Merge Patch)",
            description = "A capacity below the seat-taking guests at the table → 409 capacity-below-assigned "
                    + "(SEAT-8). \"name\": null resets the name to automatic (D-97).",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateTableRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.CAPACITY_BELOW_ASSIGNED, ProblemType.TABLE_NUMBER_TAKEN,
            ProblemType.COUPLE_TABLE_EXISTS, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingTableResponse updateTable(@PathVariable UUID weddingId, @PathVariable UUID tableId,
                                     @RequestBody JsonNode body) {
        MergePatch<UpdateTableRequest> patch = patches.read(body, UpdateTableRequest.class);
        UpdateTableRequest p = patch.body();
        if (patch.has("number") || patch.has("coupleTable")) {
            FieldErrors errors = new FieldErrors();
            if (patch.has("number")) {
                TableFields.checkNumber(p.number(), "/number", errors);
            }
            if (patch.has("coupleTable") && p.coupleTable() == null) {
                errors.add("/coupleTable", FieldErrorCode.REQUIRED);
            }
            errors.throwIfAny();
        }
        UnaryOperator<TableFields> apply = current -> TableFields.of(
                patch.has("name") ? p.name() : current.name(),
                patch.has("capacity") ? p.capacity() : Integer.valueOf(current.capacity()),
                patch.has("shape") ? p.shape() : current.shape(),
                patch.has("posX") ? p.posX() : Integer.valueOf(current.posX()),
                patch.has("posY") ? p.posY() : Integer.valueOf(current.posY()),
                patch.has("coupleTable") ? p.coupleTable() : current.coupleTable(),
                patch.has("rotation") ? p.rotation() : Integer.valueOf(current.rotation()));
        return SeatingTableResponse.of(tables.update(WeddingId.of(weddingId), tableId, patch.has("capacity"), apply,
                patch.has("number") ? p.number() : null, p.version()));
    }

    @DeleteMapping("/tables/{tableId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteTable", summary = "Delete a table; its guests become unseated")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteTable(@PathVariable UUID weddingId, @PathVariable UUID tableId) {
        tables.delete(WeddingId.of(weddingId), tableId);
    }

    @PatchMapping(consumes = MergePatchReader.MEDIA_TYPE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateSeatingPlan",
            summary = "Edit the plan's settings: the default table size (D-95) and the hall's table limit (D-118)",
            description = "Creates the plan if needed (its version is then 0). A table limit below the plan's "
                    + "current table count is refused.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateSeatingPlanRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.HALL_TABLE_LIMIT_BELOW_TABLES, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingPlanSettingsResponse updateSeatingPlan(@PathVariable UUID weddingId, @RequestBody JsonNode body) {
        MergePatch<UpdateSeatingPlanRequest> patch = patches.read(body, UpdateSeatingPlanRequest.class);
        UpdateSeatingPlanRequest p = patch.body();
        FieldErrors errors = new FieldErrors();
        if (patch.has("defaultTableCapacity")) {
            TableFields.checkCapacity(p.defaultTableCapacity(), "/defaultTableCapacity", errors);
        }
        if (p.maxTables() != null && (p.maxTables() < 1 || p.maxTables() > TableService.MAX_TABLES)) {
            errors.add("/maxTables", FieldErrorCode.OUT_OF_RANGE);
        }
        errors.throwIfAny();
        return SeatingPlanSettingsResponse.of(plans.updateSettings(WeddingId.of(weddingId),
                patch.has("defaultTableCapacity") ? p.defaultTableCapacity() : null,
                patch.has("maxTables") ? new MaxTablesChange(p.maxTables()) : null, p.version()));
    }

    @GetMapping(path = "/suggestion", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getTableSuggestion", summary = "How many tables the guests need (D-95)",
            description = "Seat-taking guests attending plus those who haven't answered, divided by the table "
                    + "size (default: the plan's), next to the seats the plan already has.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    TableSuggestionResponse getTableSuggestion(@PathVariable UUID weddingId,
                                               @Parameter(schema = @Schema(minimum = "1", maximum = "30"))
                                               @RequestParam(required = false) Integer tableCapacity) {
        if (tableCapacity != null) {
            FieldErrors errors = new FieldErrors();
            TableFields.checkCapacity(tableCapacity, "#/query/tableCapacity", errors);
            errors.throwIfAny();
        }
        return TableSuggestionResponse.of(suggestions.suggest(WeddingId.of(weddingId), tableCapacity));
    }

    @PostMapping(path = "/tables/bulk-create", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createTables", summary = "The table inventory: add count × capacity × shape rows (D-95)",
            description = "All or nothing. The tables are named automatically, numbered with the smallest free "
                    + "numbers and laid out below the existing ones. At most 150 tables per plan, or the hall's table "
                    + "limit when one is set (D-118).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.HALL_TABLE_LIMIT_REACHED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingTableListResponse createTables(@PathVariable UUID weddingId, @RequestBody CreateTablesRequest request) {
        FieldErrors errors = new FieldErrors();
        List<InventoryRowRequest> rows = request.rows() == null ? List.of() : request.rows();
        if (request.rows() == null) {
            errors.add("/rows", FieldErrorCode.REQUIRED);
        } else if (rows.isEmpty()) {
            errors.add("/rows", FieldErrorCode.TOO_FEW_ITEMS);
        } else if (rows.size() > MAX_INVENTORY_ROWS) {
            errors.add("/rows", FieldErrorCode.TOO_MANY_ITEMS);
        }
        List<TableService.InventoryRow> inventory = new ArrayList<>();
        for (int i = 0; i < rows.size() && rows.size() <= MAX_INVENTORY_ROWS; i++) {
            InventoryRowRequest row = rows.get(i);
            if (row == null) {
                errors.add("/rows/" + i, FieldErrorCode.REQUIRED);
                continue;
            }
            if (row.count() == null) {
                errors.add("/rows/" + i + "/count", FieldErrorCode.REQUIRED);
            } else if (row.count() < 1 || row.count() > TableService.MAX_TABLES) {
                errors.add("/rows/" + i + "/count", FieldErrorCode.OUT_OF_RANGE);
            }
            TableFields.checkCapacity(row.capacity(), "/rows/" + i + "/capacity", errors);
            if (row.count() != null && row.capacity() != null) {
                inventory.add(new TableService.InventoryRow(row.count(), row.capacity(),
                        row.shape() == null ? TableShape.ROUND : row.shape()));
            }
        }
        errors.throwIfAny();
        return SeatingTableListResponse.of(tables.createBatch(WeddingId.of(weddingId), inventory));
    }

    @PostMapping(path = "/tables/bulk-delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteEmptyTables", summary = "Remove empty tables from the inventory (D-95)",
            description = "All or nothing: if any listed table has a guest, nothing is deleted (409 table-not-empty "
                    + "with their ids). deleteTable is the way to delete a table with guests.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TABLE_NOT_EMPTY, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteEmptyTables(@PathVariable UUID weddingId, @RequestBody DeleteEmptyTablesRequest request) {
        tables.deleteEmpty(WeddingId.of(weddingId), distinctIds(request.tableIds(), "/tableIds",
                TableService.MAX_TABLES));
    }

    @PostMapping(path = "/tables/from-households", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createTablesFromHouseholds",
            summary = "Seat the households' attending guests at new tables (D-96)",
            description = "One transaction. Split over several tables when they don't fit one, never splitting a "
                    + "household; automatic names follow the households (D-97).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NO_GUESTS_TO_SEAT, ProblemType.HOUSEHOLD_TOO_LARGE, ProblemType.GUEST_ALREADY_SEATED,
            ProblemType.HALL_TABLE_LIMIT_REACHED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GroupTablesResponse createTablesFromHouseholds(@PathVariable UUID weddingId,
                                                   @RequestBody CreateTablesFromHouseholdsRequest request) {
        Set<UUID> households = distinctIds(request.householdIds(), "/householdIds", MAX_GROUP_HOUSEHOLDS);
        checkGroupCapacity(request.capacity());
        return GroupTablesResponse.of(groups.fromHouseholds(WeddingId.of(weddingId),
                households.stream().map(HouseholdId::of).collect(Collectors.toCollection(LinkedHashSet::new)),
                request.capacity(), request.shape() == null ? TableShape.ROUND : request.shape()));
    }

    @PostMapping(path = "/tables/from-tag", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "createTablesFromTag",
            summary = "Seat the tag's attending guests at new tables named after the tag (D-96)",
            description = "One transaction. Split into \"<tag> 1\", \"<tag> 2\"… when they don't fit one table, "
                    + "never splitting a household.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NO_GUESTS_TO_SEAT, ProblemType.HOUSEHOLD_TOO_LARGE, ProblemType.GUEST_ALREADY_SEATED,
            ProblemType.HALL_TABLE_LIMIT_REACHED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GroupTablesResponse createTablesFromTag(@PathVariable UUID weddingId,
                                            @RequestBody CreateTablesFromTagRequest request) {
        UUID tag = required(request.tagId(), "/tagId");
        checkGroupCapacity(request.capacity());
        return GroupTablesResponse.of(groups.fromTag(WeddingId.of(weddingId), tag, request.capacity(),
                request.shape() == null ? TableShape.ROUND : request.shape()));
    }

    @PostMapping(path = "/tables/renumber", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "renumberTables", summary = "Number the tables 1…n by position on the map (D-98)",
            description = "Top to bottom, then in the reading direction within a row. Bumps the version of every "
                    + "table whose number changes.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    TableNumberListResponse renumberTables(@PathVariable UUID weddingId, @RequestBody RenumberTablesRequest request) {
        int tolerance = request.rowTolerance() == null ? TableOrdering.DEFAULT_ROW_TOLERANCE : request.rowTolerance();
        if (tolerance < 0 || tolerance > TableOrdering.MAX_ROW_TOLERANCE) {
            throw FieldErrors.single("/rowTolerance", FieldErrorCode.OUT_OF_RANGE, "Out of range.");
        }
        return new TableNumberListResponse(tables.renumber(WeddingId.of(weddingId),
                        request.readingDirection() == null ? ReadingDirection.LTR : request.readingDirection(),
                        tolerance)
                .stream().map(TableNumberResponse::of).toList());
    }

    @PostMapping(path = "/venue-items", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createVenueItem", summary = "Place a venue item on the floor map (D-99)",
            description = "At most 30 per plan. The plan is created if needed.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<VenueItemResponse> createVenueItem(@PathVariable UUID weddingId,
                                                      @RequestBody CreateVenueItemRequest request) {
        VenueItemKind kind = request.kind();
        VenueItemFields fields = VenueItemFields.of(kind, request.label(),
                request.posX() == null ? 0 : request.posX(), request.posY() == null ? 0 : request.posY(),
                request.width() != null ? request.width() : kind == null ? null : kind.defaultWidth(),
                request.height() != null ? request.height() : kind == null ? null : kind.defaultHeight(),
                request.rotation() == null ? 0 : request.rotation());
        VenueItemResponse created = VenueItemResponse.of(venueItems.create(WeddingId.of(weddingId), fields));
        return ResponseEntity.created(location(weddingId, "venue-items", created.id())).body(created);
    }

    @PatchMapping(path = "/venue-items/{itemId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateVenueItem", summary = "Move, resize, rotate or relabel a venue item (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateVenueItemRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    VenueItemResponse updateVenueItem(@PathVariable UUID weddingId, @PathVariable UUID itemId,
                                      @RequestBody JsonNode body) {
        MergePatch<UpdateVenueItemRequest> patch = patches.read(body, UpdateVenueItemRequest.class);
        UpdateVenueItemRequest p = patch.body();
        UnaryOperator<VenueItemFields> apply = current -> VenueItemFields.of(
                patch.has("kind") ? p.kind() : current.kind(),
                patch.has("label") ? p.label() : current.label(),
                patch.has("posX") ? p.posX() : Integer.valueOf(current.posX()),
                patch.has("posY") ? p.posY() : Integer.valueOf(current.posY()),
                patch.has("width") ? p.width() : Integer.valueOf(current.width()),
                patch.has("height") ? p.height() : Integer.valueOf(current.height()),
                patch.has("rotation") ? p.rotation() : Integer.valueOf(current.rotation()));
        return VenueItemResponse.of(venueItems.update(WeddingId.of(weddingId), itemId, apply, p.version()));
    }

    @DeleteMapping("/venue-items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteVenueItem", summary = "Remove a venue item from the floor map")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteVenueItem(@PathVariable UUID weddingId, @PathVariable UUID itemId) {
        venueItems.delete(WeddingId.of(weddingId), itemId);
    }

    @PostMapping(path = "/assignments", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "assignSeat", summary = "Seat an attending guest at a table",
            description = "Guarded by the table's capacity (SEAT-5) and one seat per guest (SEAT-4). An infant "
                    + "only joins a table where someone from their household sits (D-111).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.GUEST_NOT_ATTENDING, ProblemType.CAPACITY_EXCEEDED, ProblemType.GUEST_ALREADY_SEATED,
            ProblemType.INFANT_WITHOUT_FAMILY, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<AssignmentResponse> assignSeat(@PathVariable UUID weddingId,
                                                  @RequestBody AssignSeatRequest request) {
        UUID guest = required(request.guestId(), "/guestId");
        UUID table = required(request.tableId(), "/tableId");
        AssignmentResponse created = AssignmentResponse.of(
                assignments.assign(WeddingId.of(weddingId), GuestId.of(guest), table));
        return ResponseEntity.created(location(weddingId, "assignments", guest)).body(created);
    }

    @PutMapping(path = "/assignments/{guestId}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "moveSeat", summary = "Move a seated guest to another table",
            description = "fromTableId must still hold the guest, else 409 seat-changed. An infant only "
                    + "moves to a table where someone from their household sits; when the household's last "
                    + "non-infant member at a table moves, the household's infants there move along, and the "
                    + "destination must have room for all of them (D-111).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.SEAT_CHANGED, ProblemType.CAPACITY_EXCEEDED, ProblemType.GUEST_NOT_ATTENDING,
            ProblemType.INFANT_WITHOUT_FAMILY, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    AssignmentResponse moveSeat(@PathVariable UUID weddingId, @PathVariable UUID guestId,
                                @RequestBody MoveSeatRequest request) {
        FieldErrors errors = new FieldErrors();
        if (request.tableId() == null) {
            errors.add("/tableId", FieldErrorCode.REQUIRED);
        }
        if (request.fromTableId() == null) {
            errors.add("/fromTableId", FieldErrorCode.REQUIRED);
        }
        if (request.tableId() != null && request.tableId().equals(request.fromTableId())) {
            errors.add("/tableId", FieldErrorCode.MOVE_TARGET_IS_SOURCE);
        }
        errors.throwIfAny();
        return AssignmentResponse.of(assignments.move(WeddingId.of(weddingId), GuestId.of(guestId),
                request.tableId(), request.fromTableId()));
    }

    @DeleteMapping("/assignments/{guestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "unassignSeat", summary = "Unseat a guest (also when not seated); resolves a D-15 flag",
            description = "With fromTableId (an undo, D-110), only a seat at that table is removed: a guest seated "
                    + "at another table meanwhile → 409 seat-changed. When the guest is the household's last "
                    + "non-infant member at the table, the household's infants there are unseated too (D-111).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.SEAT_CHANGED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    void unassignSeat(@PathVariable UUID weddingId, @PathVariable UUID guestId,
                      @Parameter(description = "The table the client saw the guest at")
                      @RequestParam(required = false) UUID fromTableId) {
        assignments.unassign(WeddingId.of(weddingId), GuestId.of(guestId), fromTableId);
    }

    @PostMapping(path = "/households/{householdId}/seat", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "seatHousehold", summary = "Move a household to one table, all or nothing (D-123)",
            description = "One transaction (L2 → L4 → L5a → L6 ascending → L7). Without guests, every attending "
                    + "member of the household moves; with guests, exactly those, each from the table the client "
                    + "saw it at (else 409 seat-changed). Members already at the table stay. Too few free seats → "
                    + "409 not-enough-seats and nothing moves. When the household's last non-infant member leaves "
                    + "a table, its infants there move along (D-111).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NOT_ENOUGH_SEATS, ProblemType.NO_GUESTS_TO_SEAT, ProblemType.SEAT_CHANGED,
            ProblemType.GUEST_NOT_ATTENDING, ProblemType.GUEST_ALREADY_SEATED, ProblemType.INFANT_WITHOUT_FAMILY,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatHouseholdResponse seatHousehold(@PathVariable UUID weddingId, @PathVariable UUID householdId,
                                        @RequestBody SeatHouseholdRequest request) {
        UUID table = required(request.tableId(), "/tableId");
        Optional<List<Expected>> guests = Optional.empty();
        if (request.guests() != null) {
            List<HouseholdSeatMember> listed = request.guests();
            if (listed.isEmpty()) {
                throw FieldErrors.single("/guests", FieldErrorCode.TOO_FEW_ITEMS, "At least one is required.");
            }
            if (listed.size() > MAX_HOUSEHOLD_MEMBERS) {
                throw FieldErrors.single("/guests", FieldErrorCode.TOO_MANY_ITEMS,
                        "At most " + MAX_HOUSEHOLD_MEMBERS + ".");
            }
            Set<UUID> seen = new HashSet<>();
            List<Expected> expected = new ArrayList<>();
            for (int i = 0; i < listed.size(); i++) {
                HouseholdSeatMember member = listed.get(i);
                if (member == null || member.guestId() == null) {
                    throw FieldErrors.single("/guests/" + i + "/guestId", FieldErrorCode.REQUIRED, "Required.");
                }
                if (!seen.add(member.guestId())) {
                    throw FieldErrors.single("/guests", FieldErrorCode.DUPLICATE_VALUE, "Listed twice.");
                }
                expected.add(new Expected(GuestId.of(member.guestId()), member.fromTableId()));
            }
            guests = Optional.of(expected);
        }
        return SeatHouseholdResponse.of(households.seat(WeddingId.of(weddingId), HouseholdId.of(householdId), table,
                guests));
    }

    @PostMapping(path = "/reset", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "resetSeating", summary = "Unseat everyone; optionally delete every table too (D-110)",
            description = "One transaction: L5a → L6 on every table, ascending id → L7. Venue items always stay. "
                    + "Returns what it removed, so the SPA can undo it with restoreSeating.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingResetResponse resetSeating(@PathVariable UUID weddingId, @RequestBody ResetSeatingRequest request) {
        return SeatingResetResponse.of(resets.reset(WeddingId.of(weddingId),
                Boolean.TRUE.equals(request.deleteTables())));
    }

    @PostMapping(path = "/reset-by-tag", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "resetSeatingByTag", summary = "Unseat every guest with the tag (D-110)",
            description = "Tables stay, even when one ends up empty. A household's infants left at a table without "
                    + "a non-infant member of their household are unseated too (D-111) and listed in unseated. One "
                    + "transaction: L5a → L6 on every table, ascending id → L7.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingResetResponse resetSeatingByTag(@PathVariable UUID weddingId,
                                           @RequestBody ResetSeatingByTagRequest request) {
        return SeatingResetResponse.of(resets.resetByTag(WeddingId.of(weddingId), required(request.tagId(), "/tagId")));
    }

    @PostMapping(path = "/restore", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "restoreSeating", summary = "Re-create tables and seats in one step (the undo, D-110)",
            description = "One transaction: L2 asc → L4 asc → L5a → L6 on the existing target tables, ascending id "
                    + "→ new tables → L7. Seats that can't be restored (guest gone, seated elsewhere, not attending, "
                    + "table gone or full, an infant whose family isn't at the table, D-111) are skipped and "
                    + "listed, never failed; the family is seated before its infants. A taken number gets the "
                    + "smallest free one; a second couple's table loses its flag. The new tables must fit the hall's "
                    + "table limit (D-118), else nothing is restored.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.HALL_TABLE_LIMIT_REACHED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    RestoreSeatingResponse restoreSeating(@PathVariable UUID weddingId, @RequestBody RestoreSeatingRequest request) {
        List<TableDefinition> defs = request.tables() == null ? List.of() : request.tables();
        List<SeatRef> seats = request.assignments() == null ? List.of() : request.assignments();
        FieldErrors errors = new FieldErrors();
        if (defs.isEmpty() && seats.isEmpty()) {
            errors.add("/assignments", FieldErrorCode.TOO_FEW_ITEMS);
        }
        if (defs.size() > TableService.MAX_TABLES) {
            errors.add("/tables", FieldErrorCode.TOO_MANY_ITEMS);
        }
        if (seats.size() > SeatingResetService.MAX_RESTORE_SEATS) {
            errors.add("/assignments", FieldErrorCode.TOO_MANY_ITEMS);
        }
        errors.throwIfAny();
        List<RestoreTable> tablesToCreate = new ArrayList<>();
        Set<UUID> refs = new LinkedHashSet<>();
        Set<Integer> numbers = new LinkedHashSet<>();
        for (int i = 0; i < defs.size(); i++) {
            String at = "/tables/" + i;
            TableDefinition d = defs.get(i);
            if (d == null) {
                errors.add(at, FieldErrorCode.REQUIRED);
                continue;
            }
            if (d.id() == null) {
                errors.add(at + "/id", FieldErrorCode.REQUIRED);
            } else if (!refs.add(d.id())) {
                errors.add(at + "/id", FieldErrorCode.DUPLICATE_VALUE);
            }
            TableFields.checkNumber(d.number(), at + "/number", errors);
            if (d.number() != null && !numbers.add(d.number())) {
                errors.add(at + "/number", FieldErrorCode.DUPLICATE_VALUE);
            }
            if (d.groupIndex() != null && (d.groupTagId() == null || d.groupIndex() < 1 || d.groupIndex() > 999)) {
                errors.add(at + "/groupIndex", FieldErrorCode.OUT_OF_RANGE);
            }
            TableFields fields = TableFields.of(d.name(), d.capacity(), d.shape(), d.posX(), d.posY(),
                    Boolean.TRUE.equals(d.coupleTable()), d.rotation(), at, errors);
            if (fields != null && d.id() != null && d.number() != null) {
                tablesToCreate.add(new RestoreTable(d.id(), d.number(), fields, d.groupTagId(), d.groupIndex()));
            }
        }
        List<RestoreSeat> restore = new ArrayList<>();
        Set<UUID> guests = new LinkedHashSet<>();
        for (int i = 0; i < seats.size(); i++) {
            String at = "/assignments/" + i;
            SeatRef seat = seats.get(i);
            if (seat == null) {
                errors.add(at, FieldErrorCode.REQUIRED);
                continue;
            }
            if (seat.guestId() == null) {
                errors.add(at + "/guestId", FieldErrorCode.REQUIRED);
            } else if (!guests.add(seat.guestId())) {
                errors.add(at + "/guestId", FieldErrorCode.DUPLICATE_VALUE);
            }
            if (seat.tableId() == null) {
                errors.add(at + "/tableId", FieldErrorCode.REQUIRED);
            }
            if (seat.guestId() != null && seat.tableId() != null) {
                restore.add(new RestoreSeat(seat.guestId(), seat.tableId()));
            }
        }
        errors.throwIfAny();
        return RestoreSeatingResponse.of(resets.restore(WeddingId.of(weddingId), tablesToCreate, restore));
    }

    private static <T> T required(T value, String pointer) {
        if (value == null) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Required.");
        }
        return value;
    }

    private static void checkGroupCapacity(Integer capacity) {
        if (capacity != null) {
            FieldErrors errors = new FieldErrors();
            TableFields.checkCapacity(capacity, "/capacity", errors);
            errors.throwIfAny();
        }
    }

    /** 1…{@code max} distinct ids, else 400 (REQUIRED, TOO_FEW_ITEMS, TOO_MANY_ITEMS, DUPLICATE_VALUE). */
    private static Set<UUID> distinctIds(List<UUID> ids, String pointer, int max) {
        if (ids == null) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Required.");
        }
        if (ids.isEmpty()) {
            throw FieldErrors.single(pointer, FieldErrorCode.TOO_FEW_ITEMS, "At least one is required.");
        }
        if (ids.size() > max) {
            throw FieldErrors.single(pointer, FieldErrorCode.TOO_MANY_ITEMS, "At most " + max + ".");
        }
        Set<UUID> distinct = new LinkedHashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i) == null) {
                throw FieldErrors.single(pointer + "/" + i, FieldErrorCode.REQUIRED, "Required.");
            }
            if (!distinct.add(ids.get(i))) {
                throw FieldErrors.single(pointer, FieldErrorCode.DUPLICATE_VALUE, "Listed twice.");
            }
        }
        return distinct;
    }

    /** {@code Location} of a created resource: {@code …/seating/<collection>/{id}}. */
    private static URI location(UUID weddingId, String collection, UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/weddings/{weddingId}/seating/" + collection + "/{id}")
                .buildAndExpand(weddingId, id).toUri();
    }
}
