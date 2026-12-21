package com.weddingflow.seating.internal.web;

import java.net.URI;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.seating.internal.app.SeatingPreferencesService;
import com.weddingflow.seating.internal.app.SeatingPreferencesService.SubjectRef;
import com.weddingflow.seating.internal.app.SeatingSuggestionService;
import com.weddingflow.seating.internal.web.SuggestionDtos.AppliedSuggestionResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.CreateSeatingPinRequest;
import com.weddingflow.seating.internal.web.SuggestionDtos.CreateSeatingRuleRequest;
import com.weddingflow.seating.internal.web.SuggestionDtos.CreateSeatingSuggestionRequest;
import com.weddingflow.seating.internal.web.SuggestionDtos.SeatingPinResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.SeatingPreferencesResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.SeatingRuleResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.SeatingSuggestionListResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.SeatingSuggestionResponse;
import com.weddingflow.seating.internal.web.SuggestionDtos.SubjectRequest;
import com.weddingflow.seating.internal.web.SuggestionDtos.UpdateSeatingPreferencesRequest;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TextInput;
import com.weddingflow.shared.WeddingId;

/**
 * AI seating suggestions and the couple's hard constraints (API.md §B9a; SEAT-18…23, D-101…D-104):
 * keep-together / keep-apart rules, pins, free-text instructions, and the suggestion job.
 */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/seating")
@Tag(name = "seating")
class SeatingSuggestionController {

    static final int INSTRUCTIONS_MAX = 2000;

    private final SeatingPreferencesService preferences;
    private final SeatingSuggestionService suggestions;
    private final MergePatchReader patches;

    SeatingSuggestionController(SeatingPreferencesService preferences, SeatingSuggestionService suggestions,
                                MergePatchReader patches) {
        this.preferences = preferences;
        this.suggestions = suggestions;
        this.patches = patches;
    }

    // ---- preferences ------------------------------------------------------------------------------

    @GetMapping(path = "/preferences", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getSeatingPreferences",
            summary = "The couple's seating rules, pins and AI instructions, and whether AI suggestions are on")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    SeatingPreferencesResponse getSeatingPreferences(@PathVariable UUID weddingId) {
        return SeatingPreferencesResponse.of(preferences.get(WeddingId.of(weddingId)));
    }

    @PatchMapping(path = "/preferences", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateSeatingPreferences",
            summary = "Edit the free-text instructions for the AI (JSON Merge Patch)",
            description = "Versioned with the seating plan. The text is sent to the AI provider without names "
                    + "(D-102); it guides the suggestion but is never enforced (D-104).",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateSeatingPreferencesRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    SeatingPreferencesResponse updateSeatingPreferences(@PathVariable UUID weddingId, @RequestBody JsonNode body) {
        MergePatch<UpdateSeatingPreferencesRequest> patch = patches.read(body, UpdateSeatingPreferencesRequest.class);
        WeddingId wedding = WeddingId.of(weddingId);
        if (!patch.has("instructions")) {
            return SeatingPreferencesResponse.of(preferences.get(wedding));
        }
        return SeatingPreferencesResponse.of(preferences.updateInstructions(wedding,
                instructions(patch.body().instructions()), patch.body().version()));
    }

    /** API.md §A4: trimmed, NFC, line feeds allowed, other control characters rejected; blank clears. */
    static String instructions(String raw) {
        String value = TextInput.normalize(raw);
        if (value == null || value.isEmpty()) {
            return null;
        }
        if (value.length() > INSTRUCTIONS_MAX) {
            throw FieldErrors.single("/instructions", FieldErrorCode.TOO_LONG, "At most " + INSTRUCTIONS_MAX + ".");
        }
        if (TextInput.hasForbiddenControlCharacters(value, true)) {
            throw FieldErrors.single("/instructions", FieldErrorCode.INVALID_CHARACTERS,
                    "Control characters aren't allowed.");
        }
        return value;
    }

    @PostMapping(path = "/rules", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createSeatingRule", summary = "Keep two guests, households or tags together or apart",
            description = "A hard rule (D-104): the suggestion never breaks it. At most 100 per wedding; one rule "
                    + "per pair (409 seating-rule-exists).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.SEATING_RULE_EXISTS, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<SeatingRuleResponse> createSeatingRule(@PathVariable UUID weddingId,
                                                          @RequestBody CreateSeatingRuleRequest request) {
        FieldErrors errors = new FieldErrors();
        if (request.kind() == null) {
            errors.add("/kind", FieldErrorCode.REQUIRED);
        }
        checkSubject(request.a(), "/a", errors);
        checkSubject(request.b(), "/b", errors);
        errors.throwIfAny();
        SubjectRef a = request.a().ref();
        SubjectRef b = request.b().ref();
        SeatingPreferencesService.checkPair(a, b);
        SeatingRuleResponse created = SeatingRuleResponse.of(
                preferences.createRule(WeddingId.of(weddingId), request.kind(), a, b));
        return ResponseEntity.created(location(weddingId, "rules", created.id())).body(created);
    }

    @DeleteMapping("/rules/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteSeatingRule", summary = "Remove a seating rule")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteSeatingRule(@PathVariable UUID weddingId, @PathVariable UUID ruleId) {
        preferences.deleteRule(WeddingId.of(weddingId), ruleId);
    }

    @PostMapping(path = "/pins", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(operationId = "createSeatingPin",
            summary = "Pin a guest, household or tag to a table, or near a venue item",
            description = "A hard rule (D-104). One pin per subject (409 seating-rule-exists); at most 100.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.SEATING_RULE_EXISTS, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<SeatingPinResponse> createSeatingPin(@PathVariable UUID weddingId,
                                                        @RequestBody CreateSeatingPinRequest request) {
        FieldErrors errors = new FieldErrors();
        checkSubject(request.subject(), "/subject", errors);
        if ((request.tableId() == null) == (request.venueItemId() == null)) {
            errors.add("/tableId", FieldErrorCode.REQUIRED);
        }
        errors.throwIfAny();
        SeatingPinResponse created = SeatingPinResponse.of(preferences.createPin(WeddingId.of(weddingId),
                request.subject().ref(), request.tableId(), request.venueItemId()));
        return ResponseEntity.created(location(weddingId, "pins", created.id())).body(created);
    }

    @DeleteMapping("/pins/{pinId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteSeatingPin", summary = "Remove a pin")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteSeatingPin(@PathVariable UUID weddingId, @PathVariable UUID pinId) {
        preferences.deletePin(WeddingId.of(weddingId), pinId);
    }

    private static void checkSubject(SubjectRequest subject, String pointer, FieldErrors errors) {
        if (subject == null) {
            errors.add(pointer, FieldErrorCode.REQUIRED);
            return;
        }
        if (subject.type() == null) {
            errors.add(pointer + "/type", FieldErrorCode.REQUIRED);
        }
        if (subject.id() == null) {
            errors.add(pointer + "/id", FieldErrorCode.REQUIRED);
        }
    }

    // ---- suggestions ------------------------------------------------------------------------------

    @PostMapping(path = "/suggestions", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)   // documents 202; the ResponseEntity adds Location
    @Operation(operationId = "createSeatingSuggestion", summary = "Ask the AI for a seating draft (asynchronous)",
            description = "Starts a job and returns it PENDING; poll getSeatingSuggestion. One running job per "
                    + "wedding (409 suggestion-in-progress, with suggestionId); 10 a day (W6). 409 "
                    + "ai-suggestions-unavailable when the server has no Claude API key (D-101).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.AI_SUGGESTIONS_UNAVAILABLE, ProblemType.SUGGESTION_IN_PROGRESS, ProblemType.RATE_LIMITED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<SeatingSuggestionResponse> createSeatingSuggestion(
            @PathVariable UUID weddingId, @RequestBody CreateSeatingSuggestionRequest request) {
        if (request.mode() == null) {
            throw FieldErrors.single("/mode", FieldErrorCode.REQUIRED, "Required.");
        }
        SeatingSuggestionResponse created = SeatingSuggestionResponse.of(
                suggestions.create(WeddingId.of(weddingId), request.mode()));
        return ResponseEntity.accepted().location(location(weddingId, "suggestions", created.id())).body(created);
    }

    @GetMapping(path = "/suggestions", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listSeatingSuggestions", summary = "The latest suggestions, newest first")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    SeatingSuggestionListResponse listSeatingSuggestions(@PathVariable UUID weddingId) {
        return SeatingSuggestionListResponse.of(suggestions.list(WeddingId.of(weddingId)));
    }

    @GetMapping(path = "/suggestions/{suggestionId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "getSeatingSuggestion", summary = "A suggestion with its draft once READY")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    SeatingSuggestionResponse getSeatingSuggestion(@PathVariable UUID weddingId, @PathVariable UUID suggestionId) {
        return SeatingSuggestionResponse.of(suggestions.get(WeddingId.of(weddingId), suggestionId));
    }

    @PostMapping(path = "/suggestions/{suggestionId}/apply", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "applySeatingSuggestion", summary = "Write a READY draft's seats in one transaction",
            description = "Re-checks every hard rule against the current plan (D-103). FILL_EMPTY applies what "
                    + "still holds and lists the rest in skipped; START_OVER after the plan changed → 409 "
                    + "suggestion-outdated. Not READY → 409 suggestion-not-ready.")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.SUGGESTION_NOT_READY, ProblemType.SUGGESTION_OUTDATED,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    AppliedSuggestionResponse applySeatingSuggestion(@PathVariable UUID weddingId, @PathVariable UUID suggestionId) {
        return AppliedSuggestionResponse.of(suggestions.apply(WeddingId.of(weddingId), suggestionId));
    }

    @DeleteMapping("/suggestions/{suggestionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "discardSeatingSuggestion", summary = "Discard a suggestion (a running one is dropped)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void discardSeatingSuggestion(@PathVariable UUID weddingId, @PathVariable UUID suggestionId) {
        suggestions.discard(WeddingId.of(weddingId), suggestionId);
    }

    private static URI location(UUID weddingId, String collection, UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/weddings/{weddingId}/seating/" + collection + "/{id}")
                .buildAndExpand(weddingId, id).toUri();
    }
}
