package com.weddingflow.guest.internal.web;

import java.util.List;
import java.util.UUID;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import com.weddingflow.guest.internal.app.RelationService;
import com.weddingflow.guest.internal.web.GuestDtos.CreateGuestLinkRequest;
import com.weddingflow.guest.internal.web.GuestDtos.CreateRelationTypeRequest;
import com.weddingflow.guest.internal.web.GuestDtos.GuestLinkResponse;
import com.weddingflow.guest.internal.web.GuestDtos.RelationTypeResponse;
import com.weddingflow.guest.internal.web.GuestDtos.UpdateGuestLinkRequest;
import com.weddingflow.guest.internal.web.GuestDtos.UpdateRelationTypeRequest;
import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Relation types and guest links (D-116, API.md §B4a; GST-10…GST-12). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}")
@Tag(name = "guest")
class RelationController {

    private final RelationService relations;
    private final MergePatchReader patches;

    RelationController(RelationService relations, MergePatchReader patches) {
        this.relations = relations;
        this.patches = patches;
    }

    // ---- relation types -------------------------------------------------------------------------

    @GetMapping(path = "/relation-types", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listRelationTypes", summary = "The couple's own relation types with their guest counts, by name")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<RelationTypeResponse> listRelationTypes(@PathVariable UUID weddingId) {
        return relations.listTypes(WeddingId.of(weddingId)).stream().map(RelationTypeResponse::of).toList();
    }

    @PostMapping(path = "/relation-types", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createRelationType", summary = "Add a relation type (at most 50 per wedding)",
            description = "The name may not be a built-in relation (FAMILY, FRIENDS, WORK, OTHER) → 409 name-taken.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<RelationTypeResponse> createRelationType(@PathVariable UUID weddingId,
                                                            @RequestBody CreateRelationTypeRequest request) {
        RelationTypeResponse created = RelationTypeResponse.of(relations.createType(WeddingId.of(weddingId),
                request.name(), request.category()));
        return ResponseEntity.created(WebParams.location(weddingId, "relation-types", created.id())).body(created);
    }

    @PatchMapping(path = "/relation-types/{relationTypeId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateRelationType", summary = "Rename a relation type or change its category (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateRelationTypeRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    RelationTypeResponse updateRelationType(@PathVariable UUID weddingId, @PathVariable UUID relationTypeId,
                                            @RequestBody JsonNode body) {
        MergePatch<UpdateRelationTypeRequest> patch = patches.read(body, UpdateRelationTypeRequest.class);
        if (patch.has("name")) {
            WebParams.required(patch.body().name(), "/name");
        }
        if (patch.has("category")) {
            WebParams.required(patch.body().category(), "/category");
        }
        return RelationTypeResponse.of(relations.updateType(WeddingId.of(weddingId), relationTypeId,
                patch.body().name(), patch.body().category(), patch.body().version()));
    }

    @DeleteMapping("/relation-types/{relationTypeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteRelationType",
            summary = "Delete a relation type (its guests keep its category as their relation)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteRelationType(@PathVariable UUID weddingId, @PathVariable UUID relationTypeId) {
        relations.deleteType(WeddingId.of(weddingId), relationTypeId);
    }

    // ---- guest links ----------------------------------------------------------------------------

    @GetMapping(path = "/guest-links", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listGuestLinks", summary = "The wedding's guest links, or one guest's (guestId)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    List<GuestLinkResponse> listGuestLinks(@PathVariable UUID weddingId,
                                           @RequestParam(required = false) UUID guestId) {
        return relations.listLinks(WeddingId.of(weddingId), guestId).stream().map(GuestLinkResponse::of).toList();
    }

    @PostMapping(path = "/guest-links", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createGuestLink", summary = "Link two guests (symmetric; at most 2,000 per wedding)",
            description = "A guest of another wedding → 404; a self-link → 400 DUPLICATE_VALUE; an existing pair "
                    + "(either order) → 409 conflict, code LINK_EXISTS.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<GuestLinkResponse> createGuestLink(@PathVariable UUID weddingId,
                                                      @RequestBody CreateGuestLinkRequest request) {
        UUID a = WebParams.required(request.guestAId(), "/guestAId");
        UUID b = WebParams.required(request.guestBId(), "/guestBId");
        GuestLinkResponse created = GuestLinkResponse.of(relations.createLink(WeddingId.of(weddingId), a, b,
                request.label()));
        return ResponseEntity.created(WebParams.location(weddingId, "guest-links", created.id())).body(created);
    }

    @PatchMapping(path = "/guest-links/{linkId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateGuestLink", summary = "Change a link's label (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateGuestLinkRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GuestLinkResponse updateGuestLink(@PathVariable UUID weddingId, @PathVariable UUID linkId,
                                      @RequestBody JsonNode body) {
        MergePatch<UpdateGuestLinkRequest> patch = patches.read(body, UpdateGuestLinkRequest.class);
        WeddingId wedding = WeddingId.of(weddingId);
        if (!patch.has("label")) {
            return GuestLinkResponse.of(relations.updateLink(wedding, linkId, null, patch.body().version(), true));
        }
        return GuestLinkResponse.of(relations.updateLink(wedding, linkId, patch.body().label(),
                patch.body().version(), false));
    }

    @DeleteMapping("/guest-links/{linkId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteGuestLink", summary = "Remove a guest link")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteGuestLink(@PathVariable UUID weddingId, @PathVariable UUID linkId) {
        relations.deleteLink(WeddingId.of(weddingId), linkId);
    }
}
