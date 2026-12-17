package com.weddingflow.wedding.internal.web;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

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

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import tools.jackson.databind.JsonNode;

import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.MealOptionId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.internal.app.MealOptionService;
import com.weddingflow.wedding.internal.web.MembershipDtos.CreateMealOptionRequest;
import com.weddingflow.wedding.internal.web.MembershipDtos.MealOptionResponse;
import com.weddingflow.wedding.internal.web.MembershipDtos.UpdateMealOptionRequest;

/** Meal options (API.md §B3, WED-5). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/meal-options")
@Tag(name = "wedding")
class MealOptionController {

    private final MealOptionService options;
    private final MergePatchReader patches;

    MealOptionController(MealOptionService options, MergePatchReader patches) {
        this.options = options;
        this.patches = patches;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listMealOptions", summary = "Meal options, by sortOrder then name")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<MealOptionResponse> listMealOptions(@PathVariable UUID weddingId,
                                             @RequestParam(defaultValue = "false") boolean includeRetired) {
        return options.list(WeddingId.of(weddingId), includeRetired).stream().map(MealOptionResponse::of).toList();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createMealOption", summary = "Add a meal option (at most 20 active)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NAME_TAKEN, ProblemType.CONFLICT, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    ResponseEntity<MealOptionResponse> createMealOption(@PathVariable UUID weddingId,
                                                        @RequestBody CreateMealOptionRequest request) {
        MealOptionResponse created = MealOptionResponse.of(options.create(WeddingId.of(weddingId), request.name(),
                request.sortOrder() == null ? OptionalInt.empty() : OptionalInt.of(request.sortOrder())));
        return ResponseEntity.created(Requests.location(created.id())).body(created);
    }

    @PatchMapping(path = "/{mealOptionId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateMealOption", summary = "Rename or reorder a meal option (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateMealOptionRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    MealOptionResponse updateMealOption(@PathVariable UUID weddingId, @PathVariable UUID mealOptionId,
                                        @RequestBody JsonNode body) {
        MergePatch<UpdateMealOptionRequest> patch = patches.read(body, UpdateMealOptionRequest.class);
        UpdateMealOptionRequest p = patch.body();
        if (patch.has("name")) {
            Requests.required(p.name(), "/name");
        }
        if (patch.has("sortOrder")) {
            Requests.required(p.sortOrder(), "/sortOrder");
        }
        return MealOptionResponse.of(options.update(WeddingId.of(weddingId), MealOptionId.of(mealOptionId),
                Optional.ofNullable(p.name()),
                p.sortOrder() == null ? OptionalInt.empty() : OptionalInt.of(p.sortOrder()), p.version()));
    }

    @DeleteMapping("/{mealOptionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "retireMealOption", summary = "Retire a meal option (answers keep it)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void retireMealOption(@PathVariable UUID weddingId, @PathVariable UUID mealOptionId) {
        options.retire(WeddingId.of(weddingId), MealOptionId.of(mealOptionId));
    }
}
