package com.weddingflow.seating.internal.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.SeatingPlanService.AttentionView;
import com.weddingflow.seating.internal.app.SeatingPlanService.GuestView;
import com.weddingflow.seating.internal.app.SeatingPlanService.PlanView;
import com.weddingflow.seating.internal.app.SeatingPlanService.TableView;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;

/** Request and response bodies of API.md §B9. */
final class SeatingDtos {

    private SeatingDtos() {
    }

    /** The only D-15 reason in the MVP. */
    enum AttentionReason { DECLINED }

    @Schema(name = "SeatingPlan")
    record SeatingPlanResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}, format = "uuid",
                    description = "null until the first table is created (SEAT-1)") UUID planId,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<SeatingTableResponse> tables,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Attending or seated guests; the others aren't placeable") List<SeatingGuestResponse> guests) {

        static SeatingPlanResponse of(PlanView plan) {
            return new SeatingPlanResponse(plan.planId().orElse(null),
                    plan.tables().stream().map(SeatingTableResponse::of).toList(),
                    plan.guests().stream().map(SeatingGuestResponse::of).toList());
        }
    }

    @Schema(name = "SeatingTable")
    record SeatingTableResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") int capacity,
            @Schema(requiredMode = RequiredMode.REQUIRED) TableShape shape,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posX,
            @Schema(requiredMode = RequiredMode.REQUIRED) int posY,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Seat-taking guests at the table, flagged ones included (SEAT-5, D-15, D-19)")
            int seatsTaken,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = RequiredMode.REQUIRED) List<AssignmentResponse> assignments) {

        static SeatingTableResponse of(TableView view) {
            TableRow t = view.table();
            return new SeatingTableResponse(t.id(), t.name(), t.capacity(), t.shape(), t.posX(), t.posY(),
                    t.seatsTaken(), t.version(), view.assignments().stream().map(AssignmentResponse::of).toList());
        }
    }

    @Schema(name = "Assignment")
    record AssignmentResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID guestId,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID tableId,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Counts toward the table's capacity (an infant only with needsSeat, D-19)")
            boolean takesSeat,
            @Schema(requiredMode = RequiredMode.REQUIRED,
                    description = "Seated, then declined (D-15); unassign to resolve") boolean needsAttention,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"},
                    description = "DECLINED (the only reason in the MVP) while needsAttention, else null")
            String attentionReason,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) Instant attentionSince) {

        static AssignmentResponse of(AssignmentRow a) {
            return new AssignmentResponse(a.guestId(), a.tableId(), a.takesSeat(), a.needsAttention(),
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
            @Schema(requiredMode = RequiredMode.REQUIRED) List<TagRefResponse> tags) {

        static SeatingGuestResponse of(GuestView view) {
            SeatingGuest g = view.guest();
            return new SeatingGuestResponse(g.id().value(), g.firstName(), g.lastName().orElse(null),
                    g.householdId().value(), g.householdName(), g.ageGroup(), g.needsSeat(), view.rsvpStatus(),
                    view.tableId().orElse(null),
                    g.tags().stream().map(t -> new TagRefResponse(t.id(), t.name())).toList());
        }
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
            @Schema(requiredMode = RequiredMode.REQUIRED) String tableName) {

        static AttentionItemResponse of(AttentionView view) {
            AssignmentRow a = view.assignment();
            return new AttentionItemResponse(a.guestId(), a.tableId(), AttentionReason.valueOf(a.attentionReason()),
                    a.attentionSince(), new PersonName(view.guest().firstName(),
                            view.guest().lastName().orElse(null)), a.tableName());
        }
    }

    @Schema(name = "CreateTableRequest")
    record CreateTableRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, minLength = 1, maxLength = 50,
                    description = "Unique per plan, case-insensitively (D-46)") String name,
            @Schema(requiredMode = RequiredMode.REQUIRED, minimum = "1", maximum = "30") Integer capacity,
            @Schema(defaultValue = "ROUND") TableShape shape,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000", defaultValue = "0") Integer posY) {
    }

    @Schema(name = "UpdateTableRequest")
    record UpdateTableRequest(
            @Schema(minLength = 1, maxLength = 50) String name,
            @Schema(minimum = "1", maximum = "30",
                    description = "Below the seat-taking guests at the table → 409 capacity-below-assigned (SEAT-8)")
            Integer capacity,
            TableShape shape,
            @Schema(minimum = "-100000", maximum = "100000") Integer posX,
            @Schema(minimum = "-100000", maximum = "100000") Integer posY,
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
}
