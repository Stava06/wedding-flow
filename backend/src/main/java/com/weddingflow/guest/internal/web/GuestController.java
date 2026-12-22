package com.weddingflow.guest.internal.web;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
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
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.app.GuestErasureService;
import com.weddingflow.guest.internal.app.GuestInput;
import com.weddingflow.guest.internal.app.GuestListQuery;
import com.weddingflow.guest.internal.app.GuestListService;
import com.weddingflow.guest.internal.app.GuestService;
import com.weddingflow.guest.internal.app.RelationService;
import com.weddingflow.guest.internal.app.SoloGuestBatchService;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.domain.SearchTerm;
import com.weddingflow.guest.internal.web.GuestDtos.BulkCreateSoloGuestsRequest;
import com.weddingflow.guest.internal.web.GuestDtos.BulkCreateSoloGuestsResponse;
import com.weddingflow.guest.internal.web.GuestDtos.BulkDeleteGuestsRequest;
import com.weddingflow.guest.internal.web.GuestDtos.BulkDeleteGuestsResponse;
import com.weddingflow.guest.internal.web.GuestDtos.BulkSetRelationsRequest;
import com.weddingflow.guest.internal.web.GuestDtos.BulkSetRelationsResponse;
import com.weddingflow.guest.internal.web.GuestDtos.BulkTagRequest;
import com.weddingflow.guest.internal.web.GuestDtos.BulkTagResponse;
import com.weddingflow.guest.internal.web.GuestDtos.CreateGuestRequest;
import com.weddingflow.guest.internal.web.GuestDtos.GuestListPage;
import com.weddingflow.guest.internal.web.GuestDtos.GuestResponse;
import com.weddingflow.guest.internal.web.GuestDtos.MoveGuestItem;
import com.weddingflow.guest.internal.web.GuestDtos.MoveGuestsRequest;
import com.weddingflow.guest.internal.web.GuestDtos.MoveGuestsResponse;
import com.weddingflow.guest.internal.web.GuestDtos.RelationFilter;
import com.weddingflow.guest.internal.web.GuestDtos.RsvpStatusFilter;
import com.weddingflow.guest.internal.web.GuestDtos.SearchRequest;
import com.weddingflow.guest.internal.web.GuestDtos.SeatingFilter;
import com.weddingflow.guest.internal.web.GuestDtos.SideFilter;
import com.weddingflow.guest.internal.web.GuestDtos.UpdateGuestRequest;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.web.FieldErrorMapping;
import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Guests, bulk actions and erasure (API.md §B4; GST-2, GST-3, GST-8, GST-9, PRV-3). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/guests")
@Tag(name = "guest")
class GuestController {

    private final GuestService guests;
    private final GuestListService list;
    private final GuestErasureService erasure;
    private final RelationService relations;
    private final MergePatchReader patches;
    private final JsonMapper json;
    private final SoloGuestBatchService soloBatch;

    GuestController(GuestService guests, GuestListService list, GuestErasureService erasure,
                    RelationService relations, MergePatchReader patches, JsonMapper json,
                    SoloGuestBatchService soloBatch) {
        this.guests = guests;
        this.list = list;
        this.erasure = erasure;
        this.relations = relations;
        this.patches = patches;
        this.json = json;
        this.soloBatch = soloBatch;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listGuests", summary = "Guests, one page, filtered",
            description = "Repeated parameters mean any of; different parameters combine with AND. sort: lastName "
                    + "(default), firstName, householdName, createdAt; id is the tie-breaker. mealOptionId: "
                    + "attending guests whose answer has that meal (matches nobody until RSVP answers exist).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GuestListPage listGuests(@PathVariable UUID weddingId,
                             @RequestParam(required = false) List<UUID> householdId,
                             @RequestParam(required = false) List<UUID> tagId,
                             @RequestParam(required = false) List<AgeGroup> ageGroup,
                             @RequestParam(required = false) List<RsvpStatusFilter> rsvpStatus,
                             @RequestParam(required = false) List<SeatingFilter> seating,
                             @RequestParam(required = false) List<GuestOrigin> origin,
                             @RequestParam(required = false) List<UUID> mealOptionId,
                             @RequestParam(required = false) List<SideFilter> side,
                             @RequestParam(required = false) List<RelationFilter> relation,
                             @RequestParam(required = false) List<UUID> relationTypeId,
                             @RequestParam(required = false) Integer page,
                             @RequestParam(required = false) Integer size,
                             @RequestParam(required = false) String sort) {
        return GuestListPage.of(list.list(WeddingId.of(weddingId), query(householdId, tagId, ageGroup, rsvpStatus,
                seating, origin, mealOptionId, side, relation, relationTypeId, Optional.empty(), page, size, sort)));
    }

    @PostMapping(path = "/search", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "searchGuests", summary = "Guests whose name contains q (read-only)",
            description = "As listGuests, plus the name search q in the body, so names never appear in a URL "
                    + "(G-4, D-66).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    GuestListPage searchGuests(@PathVariable UUID weddingId,
                               @RequestParam(required = false) List<UUID> householdId,
                               @RequestParam(required = false) List<UUID> tagId,
                               @RequestParam(required = false) List<AgeGroup> ageGroup,
                               @RequestParam(required = false) List<RsvpStatusFilter> rsvpStatus,
                               @RequestParam(required = false) List<SeatingFilter> seating,
                               @RequestParam(required = false) List<GuestOrigin> origin,
                               @RequestParam(required = false) List<UUID> mealOptionId,
                               @RequestParam(required = false) List<SideFilter> side,
                               @RequestParam(required = false) List<RelationFilter> relation,
                               @RequestParam(required = false) List<UUID> relationTypeId,
                               @RequestParam(required = false) Integer page,
                               @RequestParam(required = false) Integer size,
                               @RequestParam(required = false) String sort,
                               @RequestBody SearchRequest request) {
        return GuestListPage.of(list.list(WeddingId.of(weddingId), query(householdId, tagId, ageGroup, rsvpStatus,
                seating, origin, mealOptionId, side, relation, relationTypeId, Optional.of(SearchTerm.of(request.q())),
                page, size, sort)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createGuest", summary = "Add a guest to a household (origin MANUAL)",
            description = "An anonymized household → 409 conflict, code ANONYMIZED.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<GuestResponse> createGuest(@PathVariable UUID weddingId, @RequestBody CreateGuestRequest request) {
        UUID household = WebParams.required(request.householdId(), "/householdId");
        GuestResponse created = GuestResponse.of(guests.create(WeddingId.of(weddingId), HouseholdId.of(household),
                request.toInput()));
        return ResponseEntity.created(WebParams.location(weddingId, "guests", created.id())).body(created);
    }

    @GetMapping(path = "/{guestId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getGuest", summary = "A guest")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    GuestResponse getGuest(@PathVariable UUID weddingId, @PathVariable UUID guestId) {
        return GuestResponse.of(guests.get(WeddingId.of(weddingId), GuestId.of(guestId)));
    }

    @PatchMapping(path = "/{guestId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateGuest", summary = "Edit a guest (JSON Merge Patch; moves use moveGuests)",
            description = "tagIds replaces the guest's tags. Anonymized guests → 409 conflict, code ANONYMIZED.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateGuestRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.CAPACITY_EXCEEDED, ProblemType.CONFLICT,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GuestResponse updateGuest(@PathVariable UUID weddingId, @PathVariable UUID guestId, @RequestBody JsonNode body) {
        MergePatch<UpdateGuestRequest> patch = patches.read(body, UpdateGuestRequest.class);
        UpdateGuestRequest p = patch.body();
        if (patch.has("ageGroup")) {
            WebParams.required(p.ageGroup(), "/ageGroup");
        }
        if (patch.has("tagIds")) {
            WebParams.required(p.tagIds(), "/tagIds");
        }
        if (patch.has("plusOneAllowance")) {
            WebParams.required(p.plusOneAllowance(), "/plusOneAllowance");
        }
        boolean relationsChange = patch.has("side") || patch.has("relation") || patch.has("relationTypeId")
                || patch.has("closeness");
        if (p.relation() != null && p.relationTypeId() != null) {
            throw FieldErrors.single("/relationTypeId", FieldErrorCode.MUTUALLY_EXCLUSIVE,
                    "Set either relation or relationTypeId, not both.");
        }
        return GuestResponse.of(guests.update(WeddingId.of(weddingId), GuestId.of(guestId), g -> new GuestInput(
                patch.has("firstName") ? p.firstName() : g.firstName(),
                patch.has("lastName") ? p.lastName() : g.lastName(),
                patch.has("ageGroup") ? p.ageGroup() : g.ageGroup(),
                // A new age group without needsSeat takes that group's D-19 default.
                patch.has("needsSeat") ? p.needsSeat() : patch.has("ageGroup") ? null : g.needsSeat(),
                patch.has("email") ? p.email() : g.email(),
                patch.has("phone") ? p.phone() : g.phone(),
                patch.has("notes") ? p.notes() : g.notes(),
                patch.has("tagIds") ? p.tagIds() : null,
                patch.has("plusOneAllowance") ? p.plusOneAllowance() : g.plusOneAllowance(),
                relationsChange ? patchedRelations(g.relations(), patch) : null), p.version(),
                patch.has("plusOneAllowance")));
    }

    /**
     * D-116: the patch's side, relation and closeness over the current ones. Setting a built-in
     * {@code relation} clears {@code relationTypeId} and the other way round.
     */
    private static GuestRelations patchedRelations(GuestRelations current, MergePatch<UpdateGuestRequest> patch) {
        UpdateGuestRequest p = patch.body();
        RelationCategory relation = current.relation();
        UUID type = current.relationTypeId();
        if (patch.has("relation")) {
            relation = p.relation();
            if (relation != null && !patch.has("relationTypeId")) {
                type = null;
            }
        }
        if (patch.has("relationTypeId")) {
            type = p.relationTypeId();
            if (type != null && !patch.has("relation")) {
                relation = null;
            }
        }
        return new GuestRelations(patch.has("side") ? p.side() : current.side(), relation, type,
                patch.has("closeness") ? p.closeness() : current.closeness());
    }

    @PostMapping(path = "/bulk-relations", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "bulkSetGuestRelations",
            summary = "Set side, relation and closeness on many guests (all or nothing; D-116)",
            description = "\"Apply to the whole family\": each of side, relation (or relationTypeId) and closeness "
                    + "present in the body is set on every listed guest; absent = unchanged, null = cleared. "
                    + "relation and relationTypeId replace each other. Erased guests → 409 conflict, code "
                    + "ANONYMIZED.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = BulkSetRelationsRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    BulkSetRelationsResponse bulkSetGuestRelations(@PathVariable UUID weddingId, @RequestBody JsonNode body) {
        if (body == null || !body.isObject()) {
            throw FieldErrors.single("", FieldErrorCode.MALFORMED_BODY, "The body must be a JSON object.");
        }
        BulkSetRelationsRequest request;
        try {
            request = json.treeToValue(body, BulkSetRelationsRequest.class);
        } catch (JacksonException e) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.",
                    java.util.Map.of("errors", FieldErrorMapping.items(e)));
        }
        if (request.relation() != null && request.relationTypeId() != null) {
            throw FieldErrors.single("/relationTypeId", FieldErrorCode.MUTUALLY_EXCLUSIVE,
                    "Set either relation or relationTypeId, not both.");
        }
        boolean setRelation = body.has("relation") || body.has("relationTypeId");
        GuestRelations values = new GuestRelations(request.side(), request.relation(), request.relationTypeId(),
                request.closeness());
        return new BulkSetRelationsResponse(relations.bulkSet(WeddingId.of(weddingId), request.guestIds(),
                body.has("side"), setRelation, body.has("closeness"), values).stream()
                .map(GuestResponse::of).toList());
    }

    @DeleteMapping("/{guestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteGuest", summary = "Delete a guest (with its answer and seat)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteGuest(@PathVariable UUID weddingId, @PathVariable UUID guestId) {
        guests.delete(WeddingId.of(weddingId), GuestId.of(guestId));
    }

    @PostMapping(path = "/{guestId}/erasure", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "eraseGuest", summary = "Erase a guest's personal data (idempotent)",
            description = "PRV-3: placeholders replace the personal data; works on archived and cancelled "
                    + "weddings (D-37).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    GuestResponse eraseGuest(@PathVariable UUID weddingId, @PathVariable UUID guestId) {
        return GuestResponse.of(erasure.erase(WeddingId.of(weddingId), GuestId.of(guestId)));
    }

    @PostMapping(path = "/bulk-tag", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "bulkTagGuests", summary = "Add and remove tags on many guests (all or nothing)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    BulkTagResponse bulkTagGuests(@PathVariable UUID weddingId, @RequestBody BulkTagRequest request) {
        return new BulkTagResponse(guests.bulkTag(WeddingId.of(weddingId), request.guestIds(), request.addTagIds(),
                request.removeTagIds()));
    }

    @PostMapping(path = "/bulk-create", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "bulkCreateSoloGuests", summary = "Add 1–200 people, each as a solo guest (all or nothing)",
            description = "\"Add from contacts\" (D-119). Each person becomes a solo guest (D-112): a household of "
                    + "one named after them, with their email and phone as its contact, and its invitation, all in "
                    + "one transaction. Field errors point at /guests/<i>/<field>. Idempotency-Key is required "
                    + "(D-33): a retry with the same key and body replays the first response (ids only); the same "
                    + "key with another body → 422. At most 30 requests an hour per user (API.md §A8 W7; a replay "
                    + "is free) → 429 with Retry-After.",
            parameters = @Parameter(name = IdempotencyKey.HEADER, in = ParameterIn.HEADER, required = true,
                    schema = @Schema(type = "string", maxLength = 255, pattern = "^[A-Za-z0-9._:-]+$")))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.IDEMPOTENCY_KEY_REUSED, ProblemType.RATE_LIMITED, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    BulkCreateSoloGuestsResponse bulkCreateSoloGuests(@PathVariable UUID weddingId,
                                                      @Parameter(hidden = true)
                                                      @RequestHeader(value = IdempotencyKey.HEADER, required = false)
                                                      String key,
                                                      @RequestBody BulkCreateSoloGuestsRequest request) {
        IdempotencyKey idempotencyKey = IdempotencyKey.parse(key);
        List<GuestInput> people = request.guests() == null ? List.of()
                : java.util.stream.IntStream.range(0, request.guests().size())
                        .mapToObj(i -> WebParams.required(request.guests().get(i), "/guests")
                                .toInput("/guests/" + i)).toList();
        return BulkCreateSoloGuestsResponse.of(soloBatch.create(WeddingId.of(weddingId), idempotencyKey, people));
    }

    @PostMapping(path = "/bulk-delete", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "bulkDeleteGuests", summary = "Delete many guests (all or nothing)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    BulkDeleteGuestsResponse bulkDeleteGuests(@PathVariable UUID weddingId,
                                              @RequestBody BulkDeleteGuestsRequest request) {
        return new BulkDeleteGuestsResponse(guests.bulkDelete(WeddingId.of(weddingId), request.guestIds()));
    }

    @PostMapping(path = "/move", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "moveGuests", summary = "Move guests to another household",
            description = "Each item carries the version and household the client saw; any mismatch → 409 "
                    + "stale-version with staleIds. Moved plus-ones become MANUAL (D-38); the households' open "
                    + "RSVP forms become stale (D-27). An anonymized target household or guest → 409 conflict, "
                    + "code ANONYMIZED.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    MoveGuestsResponse moveGuests(@PathVariable UUID weddingId, @RequestBody MoveGuestsRequest request) {
        UUID target = WebParams.required(request.targetHouseholdId(), "/targetHouseholdId");
        List<MoveGuestItem> items = request.guests() == null ? List.of() : request.guests();
        List<GuestService.MoveItem> moves = new java.util.ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            MoveGuestItem item = WebParams.required(items.get(i), "/guests/" + i);
            moves.add(new GuestService.MoveItem(WebParams.required(item.id(), "/guests/" + i + "/id"),
                    WebParams.version(item.version(), "/guests/" + i + "/version"),
                    WebParams.required(item.fromHouseholdId(), "/guests/" + i + "/fromHouseholdId")));
        }
        return new MoveGuestsResponse(guests.move(WeddingId.of(weddingId), HouseholdId.of(target), moves).stream()
                .map(GuestResponse::of).toList());
    }

    private static GuestListQuery query(List<UUID> householdId, List<UUID> tagId, List<AgeGroup> ageGroup,
                                        List<RsvpStatusFilter> rsvpStatus, List<SeatingFilter> seating,
                                        List<GuestOrigin> origin, List<UUID> mealOptionId, List<SideFilter> side,
                                        List<RelationFilter> relation, List<UUID> relationTypeId,
                                        Optional<SearchTerm> term, Integer page,
                                        Integer size, String sort) {
        return new GuestListQuery(WebParams.set(householdId), WebParams.set(tagId), WebParams.set(ageGroup),
                WebParams.set(origin), WebParams.names(rsvpStatus), WebParams.names(seating),
                WebParams.set(mealOptionId), term,
                WebParams.guestSort(sort), WebParams.page(page, size), WebParams.names(side),
                WebParams.names(relation), WebParams.set(relationTypeId));
    }
}
