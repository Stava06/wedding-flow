package com.weddingflow.guest.internal.web;

import java.util.List;
import java.util.Optional;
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

import com.weddingflow.guest.internal.app.GuestInput;
import com.weddingflow.guest.internal.app.HouseholdInput;
import com.weddingflow.guest.internal.app.HouseholdService;
import com.weddingflow.guest.internal.domain.SearchTerm;
import com.weddingflow.guest.internal.web.GuestDtos.CreateHouseholdRequest;
import com.weddingflow.guest.internal.web.GuestDtos.HouseholdDetailResponse;
import com.weddingflow.guest.internal.web.GuestDtos.HouseholdPage;
import com.weddingflow.guest.internal.web.GuestDtos.HouseholdResponse;
import com.weddingflow.guest.internal.web.GuestDtos.SearchRequest;
import com.weddingflow.guest.internal.web.GuestDtos.UpdateHouseholdRequest;
import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;

/** Households (API.md §B4, GST-1). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/households")
@Tag(name = "guest")
class HouseholdController {

    private final HouseholdService households;
    private final MergePatchReader patches;

    HouseholdController(HouseholdService households, MergePatchReader patches) {
        this.households = households;
        this.patches = patches;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listHouseholds", summary = "Households, one page (sort: displayName, createdAt)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    HouseholdPage listHouseholds(@PathVariable UUID weddingId, @RequestParam(required = false) Integer page,
                                 @RequestParam(required = false) Integer size,
                                 @RequestParam(required = false) String sort) {
        return HouseholdPage.of(households.list(WeddingId.of(weddingId), Optional.empty(),
                WebParams.householdSort(sort), WebParams.page(page, size)));
    }

    @PostMapping(path = "/search", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.OK)
    @Operation(operationId = "searchHouseholds", summary = "Households whose name contains q (read-only)",
            description = "As listHouseholds, plus the name search q in the body, so names never appear in a "
                    + "URL (G-4, D-66).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    HouseholdPage searchHouseholds(@PathVariable UUID weddingId, @RequestParam(required = false) Integer page,
                                   @RequestParam(required = false) Integer size,
                                   @RequestParam(required = false) String sort, @RequestBody SearchRequest request) {
        return HouseholdPage.of(households.list(WeddingId.of(weddingId), Optional.of(SearchTerm.of(request.q())),
                WebParams.householdSort(sort), WebParams.page(page, size)));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createHousehold", summary = "Add a household with 0–20 members",
            description = "Creates the household's invitation in the same transaction (INV-1). \"Add guest\" "
                    + "(D-112) is this call with one guest and no displayName: the household is named after the "
                    + "guest, and household, guest and invitation are created atomically.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<HouseholdDetailResponse> createHousehold(@PathVariable UUID weddingId,
                                                            @RequestBody CreateHouseholdRequest request) {
        List<GuestInput> members = request.guests() == null ? List.of()
                : java.util.stream.IntStream.range(0, request.guests().size())
                        .mapToObj(i -> WebParams.required(request.guests().get(i), "/guests")
                                .toInput("/guests/" + i)).toList();
        HouseholdDetailResponse created = HouseholdDetailResponse.of(
                households.create(WeddingId.of(weddingId), request.toInput(), members));
        return ResponseEntity.created(WebParams.location(weddingId, "households", created.id())).body(created);
    }

    @GetMapping(path = "/{householdId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getHousehold", summary = "A household with its members and their RSVP answers",
            description = "Dietary notes only for EDITOR and OWNER (D-57).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    HouseholdDetailResponse getHousehold(@PathVariable UUID weddingId, @PathVariable UUID householdId) {
        return HouseholdDetailResponse.of(households.get(WeddingId.of(weddingId), HouseholdId.of(householdId)));
    }

    @PatchMapping(path = "/{householdId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateHousehold", summary = "Edit a household (JSON Merge Patch)",
            description = "Lowering plusOneAllowance below the plus-ones already named → 409 conflict, "
                    + "code ALLOWANCE_BELOW_PLUS_ONES. Anonymized households → 409 conflict, code ANONYMIZED.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateHouseholdRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    HouseholdResponse updateHousehold(@PathVariable UUID weddingId, @PathVariable UUID householdId,
                                      @RequestBody JsonNode body) {
        MergePatch<UpdateHouseholdRequest> patch = patches.read(body, UpdateHouseholdRequest.class);
        UpdateHouseholdRequest p = patch.body();
        return HouseholdResponse.of(households.update(WeddingId.of(weddingId), HouseholdId.of(householdId),
                h -> new HouseholdInput(
                        patch.has("displayName") ? p.displayName() : h.displayName(),
                        patch.has("contactEmail") ? p.contactEmail() : h.contactEmail(),
                        patch.has("contactPhone") ? p.contactPhone() : h.contactPhone(),
                        patch.has("plusOneAllowance") ? p.plusOneAllowance() : h.plusOneAllowance(),
                        patch.has("notes") ? p.notes() : h.notes()),
                p.version()));
    }

    @DeleteMapping("/{householdId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteHousehold", summary = "Delete a household, its members and its invitation")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteHousehold(@PathVariable UUID weddingId, @PathVariable UUID householdId) {
        households.delete(WeddingId.of(weddingId), HouseholdId.of(householdId));
    }
}
