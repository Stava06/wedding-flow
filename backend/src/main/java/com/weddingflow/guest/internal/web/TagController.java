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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import com.weddingflow.guest.internal.app.TagService;
import com.weddingflow.guest.internal.web.GuestDtos.CreateTagRequest;
import com.weddingflow.guest.internal.web.GuestDtos.TagResponse;
import com.weddingflow.guest.internal.web.GuestDtos.UpdateTagRequest;
import com.weddingflow.platform.web.MergePatch;
import com.weddingflow.platform.web.MergePatchReader;
import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TagId;
import com.weddingflow.shared.WeddingId;

/** Tags (API.md §B4, GST-4). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/tags")
@Tag(name = "guest")
class TagController {

    private final TagService tags;
    private final MergePatchReader patches;

    TagController(TagService tags, MergePatchReader patches) {
        this.tags = tags;
        this.patches = patches;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listTags", summary = "Tags with their guest counts, by name")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<TagResponse> listTags(@PathVariable UUID weddingId) {
        return tags.list(WeddingId.of(weddingId)).stream().map(TagResponse::of).toList();
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createTag", summary = "Add a tag (at most 200 per wedding)")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<TagResponse> createTag(@PathVariable UUID weddingId, @RequestBody CreateTagRequest request) {
        TagResponse created = TagResponse.of(tags.create(WeddingId.of(weddingId), request.name()));
        return ResponseEntity.created(WebParams.location(weddingId, "tags", created.id())).body(created);
    }

    @PatchMapping(path = "/{tagId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateTag", summary = "Rename a tag (JSON Merge Patch)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateTagRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.WEDDING_ARCHIVED, ProblemType.NAME_TAKEN, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    TagResponse updateTag(@PathVariable UUID weddingId, @PathVariable UUID tagId, @RequestBody JsonNode body) {
        MergePatch<UpdateTagRequest> patch = patches.read(body, UpdateTagRequest.class);
        if (patch.has("name")) {
            WebParams.required(patch.body().name(), "/name");
        }
        return TagResponse.of(tags.update(WeddingId.of(weddingId), TagId.of(tagId), patch.body().name(),
                patch.body().version()));
    }

    @DeleteMapping("/{tagId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "deleteTag", summary = "Delete a tag (its links go with it)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void deleteTag(@PathVariable UUID weddingId, @PathVariable UUID tagId) {
        tags.delete(WeddingId.of(weddingId), TagId.of(tagId));
    }
}
