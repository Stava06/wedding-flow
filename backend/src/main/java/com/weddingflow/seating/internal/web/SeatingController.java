package com.weddingflow.seating.internal.web;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

import io.swagger.v3.oas.annotations.Operation;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.seating.internal.app.AssignmentService;
import com.weddingflow.seating.internal.app.SeatingPlanService;
import com.weddingflow.seating.internal.app.TableService;
import com.weddingflow.seating.internal.domain.TableFields;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.web.SeatingDtos.AssignSeatRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.AssignmentResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.AttentionItemResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.CreateTableRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.MoveSeatRequest;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingPlanResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.SeatingTableResponse;
import com.weddingflow.seating.internal.web.SeatingDtos.UpdateTableRequest;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Seating (API.md §B9; SEAT-1…9, D-15, D-19, D-29). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/seating")
@Tag(name = "seating")
class SeatingController {

    private final SeatingPlanService plans;
    private final TableService tables;
    private final AssignmentService assignments;
    private final MergePatchReader patches;

    SeatingController(SeatingPlanService plans, TableService tables, AssignmentService assignments,
                      MergePatchReader patches) {
        this.plans = plans;
        this.tables = tables;
        this.assignments = assignments;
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
            summary = "Seated guests who then declined (D-15), oldest first; unassign to resolve")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<AttentionItemResponse> listSeatingAttention(@PathVariable UUID weddingId) {
        return plans.attention(WeddingId.of(weddingId)).stream().map(AttentionItemResponse::of).toList();
    }

    @PostMapping(path = "/tables", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createTable", summary = "Add a table (the plan is created with the first one)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<SeatingTableResponse> createTable(@PathVariable UUID weddingId,
                                                     @RequestBody CreateTableRequest request) {
        TableFields fields = TableFields.of(request.name(), request.capacity(),
                request.shape() == null ? TableShape.ROUND : request.shape(),
                request.posX() == null ? 0 : request.posX(), request.posY() == null ? 0 : request.posY());
        SeatingTableResponse created = SeatingTableResponse.of(tables.create(WeddingId.of(weddingId), fields));
        return ResponseEntity.created(location(weddingId, "tables", created.id())).body(created);
    }

    @PatchMapping(path = "/tables/{tableId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateTable", summary = "Edit a table (JSON Merge Patch)",
            description = "A capacity below the seat-taking guests at the table → 409 capacity-below-assigned "
                    + "(SEAT-8).",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateTableRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.CAPACITY_BELOW_ASSIGNED, ProblemType.NAME_TAKEN,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingTableResponse updateTable(@PathVariable UUID weddingId, @PathVariable UUID tableId,
                                     @RequestBody JsonNode body) {
        MergePatch<UpdateTableRequest> patch = patches.read(body, UpdateTableRequest.class);
        UpdateTableRequest p = patch.body();
        UnaryOperator<TableFields> apply = current -> TableFields.of(
                patch.has("name") ? p.name() : current.name(),
                patch.has("capacity") ? p.capacity() : Integer.valueOf(current.capacity()),
                patch.has("shape") ? p.shape() : current.shape(),
                patch.has("posX") ? p.posX() : Integer.valueOf(current.posX()),
                patch.has("posY") ? p.posY() : Integer.valueOf(current.posY()));
        return SeatingTableResponse.of(tables.update(WeddingId.of(weddingId), tableId, patch.has("capacity"), apply,
                p.version()));
    }

    @DeleteMapping("/tables/{tableId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteTable", summary = "Delete a table; its guests become unseated")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteTable(@PathVariable UUID weddingId, @PathVariable UUID tableId) {
        tables.delete(WeddingId.of(weddingId), tableId);
    }

    @PostMapping(path = "/assignments", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "assignSeat", summary = "Seat an attending guest at a table",
            description = "Guarded by the table's capacity (SEAT-5) and one seat per guest (SEAT-4).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.GUEST_NOT_ATTENDING, ProblemType.CAPACITY_EXCEEDED, ProblemType.GUEST_ALREADY_SEATED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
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
            description = "fromTableId must still hold the guest, else 409 seat-changed.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.SEAT_CHANGED, ProblemType.CAPACITY_EXCEEDED, ProblemType.GUEST_NOT_ATTENDING,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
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
    @Operation(operationId = "unassignSeat", summary = "Unseat a guest (also when not seated); resolves a D-15 flag")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void unassignSeat(@PathVariable UUID weddingId, @PathVariable UUID guestId) {
        assignments.unassign(WeddingId.of(weddingId), GuestId.of(guestId));
    }

    private static <T> T required(T value, String pointer) {
        if (value == null) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Required.");
        }
        return value;
    }

    /** {@code Location} of a created resource: {@code …/seating/<collection>/{id}}. */
    private static URI location(UUID weddingId, String collection, UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/weddings/{weddingId}/seating/" + collection + "/{id}")
                .buildAndExpand(weddingId, id).toUri();
    }
}
