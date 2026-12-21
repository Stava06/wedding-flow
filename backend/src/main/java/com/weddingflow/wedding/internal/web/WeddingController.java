package com.weddingflow.wedding.internal.web;

import java.util.UUID;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import tools.jackson.databind.JsonNode;

import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.internal.app.WeddingChanges;
import com.weddingflow.wedding.internal.app.WeddingDeletionService;
import com.weddingflow.wedding.internal.app.WeddingLifecycleService;
import com.weddingflow.wedding.internal.app.WeddingService;
import com.weddingflow.wedding.internal.domain.WeddingDetails;
import com.weddingflow.wedding.internal.web.WeddingDtos.CancelWeddingRequest;
import com.weddingflow.wedding.internal.web.WeddingDtos.CreateWeddingRequest;
import com.weddingflow.wedding.internal.web.WeddingDtos.DeleteWeddingRequest;
import com.weddingflow.wedding.internal.web.WeddingDtos.UpdateWeddingRequest;
import com.weddingflow.wedding.internal.web.WeddingDtos.WeddingResponse;

/** Weddings and their lifecycle (API.md §B3; WED-1…4, WED-6, WED-7). */
@RestController
@RequestMapping("/api/v1/weddings")
@Tag(name = "wedding")
class WeddingController {

    private final WeddingService weddings;
    private final WeddingLifecycleService lifecycle;
    private final WeddingDeletionService deletion;
    private final MergePatchReader patches;

    WeddingController(WeddingService weddings, WeddingLifecycleService lifecycle, WeddingDeletionService deletion,
                      MergePatchReader patches) {
        this.weddings = weddings;
        this.lifecycle = lifecycle;
        this.deletion = deletion;
        this.patches = patches;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createWedding", summary = "Create a wedding in the caller's personal workspace",
            description = "The caller becomes its OWNER (WED-1, WED-7).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<WeddingResponse> createWedding(@RequestBody CreateWeddingRequest request) {
        WeddingResponse created = WeddingResponse.of(weddings.create(request.toDetails()));
        return ResponseEntity.created(Requests.location(created.id())).body(created);
    }

    @GetMapping(path = "/{weddingId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getWedding", summary = "A wedding with the caller's role")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    WeddingResponse getWedding(@PathVariable UUID weddingId) {
        return WeddingResponse.of(weddings.get(WeddingId.of(weddingId)));
    }

    @PatchMapping(path = "/{weddingId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateWedding", summary = "Edit a wedding's details (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateWeddingRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    WeddingResponse updateWedding(@PathVariable UUID weddingId, @RequestBody JsonNode body) {
        MergePatch<UpdateWeddingRequest> patch = patches.read(body, UpdateWeddingRequest.class);
        UpdateWeddingRequest p = patch.body();
        Function<WeddingDetails, WeddingDetails> apply = d -> new WeddingDetails(
                patch.has("displayName") ? p.displayName() : d.displayName(),
                patch.has("partner1Name") ? p.partner1Name() : d.partner1Name(),
                patch.has("partner2Name") ? p.partner2Name() : d.partner2Name(),
                patch.has("eventDate") ? p.eventDate() : d.eventDate(),
                patch.has("startTime") ? p.startTime() : d.startTime(),
                patch.has("timeZone") ? p.timeZone() : d.timeZone(),
                patch.has("venueName") ? p.venueName() : d.venueName(),
                patch.has("venueAddress") ? p.venueAddress() : d.venueAddress(),
                patch.has("currency") ? p.currency() : d.currency(),
                patch.has("rsvpDeadline") ? p.rsvpDeadline() : d.rsvpDeadline(),
                patch.has("expectedGuestCount") ? p.expectedGuestCount() : d.expectedGuestCount(),
                patch.has("locale") ? p.locale() : d.locale(),
                patch.has("invitationMessage") ? p.invitationMessage() : d.invitationMessage(),
                patch.has("contactEmail") ? p.contactEmail() : d.contactEmail());
        return WeddingResponse.of(weddings.update(WeddingId.of(weddingId),
                new WeddingChanges(apply, p.version())));
    }

    @PostMapping(path = "/{weddingId}/cancellation", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "cancelWedding", summary = "Cancel a wedding in planning (irreversible)",
            description = "Afterwards the wedding is read-only (D-23, D-37). Revokes every pending co-owner "
                    + "invite and cancels its queued email.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.WEDDING_NOT_PLANNING, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    WeddingResponse cancelWedding(@PathVariable UUID weddingId, @RequestBody CancelWeddingRequest request) {
        return WeddingResponse.of(lifecycle.cancel(WeddingId.of(weddingId), Requests.version(request.version())));
    }

    @PostMapping(path = "/{weddingId}/deletion", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteWedding", summary = "Delete a wedding and all its data (typed confirmation)",
            description = "confirmName must equal the wedding's displayName (trimmed, case-sensitive). Works on "
                    + "every status (WED-6, D-28).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    void deleteWedding(@PathVariable UUID weddingId, @RequestBody DeleteWeddingRequest request) {
        deletion.delete(WeddingId.of(weddingId), Requests.required(request.confirmName(), "/confirmName"));
    }
}
