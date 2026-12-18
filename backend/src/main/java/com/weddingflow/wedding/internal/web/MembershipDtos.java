package com.weddingflow.wedding.internal.web;

import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.internal.app.MealOptionView;
import com.weddingflow.wedding.internal.app.MemberInviteView;
import com.weddingflow.wedding.internal.app.MemberView;

/** Request and response bodies of API.md §B2 (members, invites) and §B3 (meal options). */
final class MembershipDtos {

    private MembershipDtos() {
    }

    @Schema(name = "Member")
    record MemberResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID userId,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingRole role,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant joinedAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static MemberResponse of(MemberView view) {
            return new MemberResponse(view.userId(), view.displayName().orElse(null), view.email().orElse(null),
                    view.role(), view.joinedAt(), view.version());
        }
    }

    @Schema(name = "UpdateMemberRoleRequest")
    record UpdateMemberRoleRequest(WeddingRole role, @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }

    @Schema(name = "MemberInvite")
    record MemberInviteResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"OWNER", "EDITOR"}) WeddingRole role,
            @Schema(requiredMode = RequiredMode.REQUIRED) MemberInviteView.Status status,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant expiresAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID invitedByUserId) {

        static MemberInviteResponse of(MemberInviteView view) {
            return new MemberInviteResponse(view.id(), view.email(), view.role(), view.status(), view.expiresAt(),
                    view.createdAt(), view.invitedByUserId());
        }
    }

    @Schema(name = "CreateMemberInviteRequest")
    record CreateMemberInviteRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 320) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"OWNER", "EDITOR"}) WeddingRole role) {
    }

    @Schema(name = "AcceptMemberInviteRequest")
    record AcceptMemberInviteRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, pattern = "^[A-Za-z0-9_-]{43}$") String token) {

        @Override
        public String toString() {
            return "AcceptMemberInviteRequest[token=<redacted>]";
        }
    }

    @Schema(name = "AcceptMemberInviteResponse")
    record AcceptMemberInviteResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID weddingId,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingRole role) {
    }

    @Schema(name = "MealOption")
    record MealOptionResponse(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = RequiredMode.REQUIRED) int sortOrder,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean retired,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {

        static MealOptionResponse of(MealOptionView view) {
            return new MealOptionResponse(view.id(), view.name(), view.sortOrder(), view.retired(), view.version());
        }
    }

    @Schema(name = "CreateMealOptionRequest")
    record CreateMealOptionRequest(
            @Schema(requiredMode = RequiredMode.REQUIRED, maxLength = 100) String name,
            @Schema(minimum = "0", maximum = "1000", defaultValue = "0") Integer sortOrder) {
    }

    @Schema(name = "UpdateMealOptionRequest")
    record UpdateMealOptionRequest(
            @Schema(maxLength = 100) String name,
            @Schema(minimum = "0", maximum = "1000") Integer sortOrder,
            @Schema(requiredMode = RequiredMode.REQUIRED) long version) {
    }
}
