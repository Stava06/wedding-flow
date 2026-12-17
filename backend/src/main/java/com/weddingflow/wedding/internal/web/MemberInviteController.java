package com.weddingflow.wedding.internal.web;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.MemberInviteId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.internal.app.MemberInviteService;
import com.weddingflow.wedding.internal.web.MembershipDtos.AcceptMemberInviteRequest;
import com.weddingflow.wedding.internal.web.MembershipDtos.AcceptMemberInviteResponse;
import com.weddingflow.wedding.internal.web.MembershipDtos.CreateMemberInviteRequest;
import com.weddingflow.wedding.internal.web.MembershipDtos.MemberInviteResponse;

/** Co-owner invites (API.md §B2; IAM-6, D-26). */
@RestController
@Tag(name = "wedding")
class MemberInviteController {

    private static final String INVITES = "/api/v1/weddings/{weddingId}/member-invites";

    private final MemberInviteService invites;

    MemberInviteController(MemberInviteService invites) {
        this.invites = invites;
    }

    @GetMapping(path = INVITES, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "listMemberInvites", summary = "Open co-owner invites (pending and expired)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    List<MemberInviteResponse> listMemberInvites(@PathVariable UUID weddingId) {
        return invites.list(WeddingId.of(weddingId)).stream().map(MemberInviteResponse::of).toList();
    }

    @PostMapping(path = INVITES, consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)   // documents 201; the ResponseEntity adds Location
    @Operation(operationId = "createMemberInvite", summary = "Invite a co-owner or editor by email",
            description = "Revokes any open invite to the same address and emails a single-use link valid for "
                    + "7 days. An address that already belongs to a member → 400 code ALREADY_MEMBER.")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.NOT_FOUND, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.WEDDING_ARCHIVED,
            ProblemType.INVITE_PENDING, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    ResponseEntity<MemberInviteResponse> createMemberInvite(@PathVariable UUID weddingId,
                                                            @RequestBody CreateMemberInviteRequest request) {
        MemberInviteResponse created = MemberInviteResponse.of(invites.create(WeddingId.of(weddingId),
                Requests.required(request.email(), "/email"), Requests.required(request.role(), "/role")));
        return ResponseEntity.created(Requests.location(created.id())).body(created);
    }

    @DeleteMapping(INVITES + "/{inviteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(operationId = "revokeMemberInvite", summary = "Revoke a co-owner invite (204 also when closed)")
    @ProblemTypes({ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN, ProblemType.NOT_FOUND,
            ProblemType.WEDDING_ARCHIVED, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR})
    void revokeMemberInvite(@PathVariable UUID weddingId, @PathVariable UUID inviteId) {
        invites.revoke(WeddingId.of(weddingId), MemberInviteId.of(inviteId));
    }

    @PostMapping(path = "/api/v1/member-invites/acceptance", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "acceptMemberInvite", summary = "Accept a co-owner invite",
            description = "The token travels in the body only. Every failure (unknown, expired, revoked, used, "
                    + "email mismatch or unverified, read-only wedding) is the same 404 invalid-invite (D-26).")
    @ProblemTypes({ProblemType.VALIDATION_FAILED, ProblemType.UNAUTHENTICATED, ProblemType.FORBIDDEN,
            ProblemType.INVALID_INVITE, ProblemType.UNSUPPORTED_MEDIA_TYPE, ProblemType.TEMPORARILY_UNAVAILABLE,
            ProblemType.INTERNAL_ERROR})
    AcceptMemberInviteResponse acceptMemberInvite(@RequestBody AcceptMemberInviteRequest request) {
        MemberInviteService.Accepted accepted = invites.accept(request.token() == null ? "" : request.token());
        return new AcceptMemberInviteResponse(accepted.weddingId(), accepted.role());
    }
}
