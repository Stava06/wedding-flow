package com.weddingflow.wedding.internal.web;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.internal.app.MembershipService;
import com.weddingflow.wedding.internal.web.MembershipDtos.MemberResponse;
import com.weddingflow.wedding.internal.web.MembershipDtos.UpdateMemberRoleRequest;

/** Wedding members (API.md §B2; IAM-5, IAM-6, D-47). */
@RestController
@RequestMapping("/api/v1/weddings/{weddingId}/members")
@Tag(name = "wedding")
class MemberController {

    private final MembershipService members;
    private final MergePatchReader patches;

    MemberController(MembershipService members, MergePatchReader patches) {
        this.members = members;
        this.patches = patches;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listMembers", summary = "The wedding's members")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    List<MemberResponse> listMembers(@PathVariable UUID weddingId) {
        return members.list(WeddingId.of(weddingId)).stream().map(MemberResponse::of).toList();
    }

    @PatchMapping(path = "/{userId}", consumes = MergePatchReader.MEDIA_TYPE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "updateMemberRole", summary = "Change a member's role (JSON Merge Patch)",
            description = "Allowed on read-only weddings (D-47). Demoting the last OWNER is refused on every status.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
                    mediaType = MergePatchReader.MEDIA_TYPE,
                    schema = @Schema(implementation = UpdateMemberRoleRequest.class))))
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.STALE_VERSION,
            ProblemType.LAST_OWNER, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    MemberResponse updateMemberRole(@PathVariable UUID weddingId, @PathVariable UUID userId,
                                    @RequestBody JsonNode body) {
        MergePatch<UpdateMemberRoleRequest> patch = patches.read(body, UpdateMemberRoleRequest.class);
        UpdateMemberRoleRequest p = patch.body();
        return MemberResponse.of(members.updateRole(WeddingId.of(weddingId), UserId.of(userId),
                Requests.required(p.role(), "/role"), p.version()));
    }

    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "removeMember", summary = "Remove a member, or leave (userId = self)",
            description = "On a read-only wedding the last OWNER may leave (D-47).")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.LAST_OWNER, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void removeMember(@PathVariable UUID weddingId, @PathVariable UUID userId) {
        members.remove(WeddingId.of(weddingId), UserId.of(userId));
    }
}
