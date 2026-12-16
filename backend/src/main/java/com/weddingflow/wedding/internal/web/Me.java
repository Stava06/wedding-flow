package com.weddingflow.wedding.internal.web;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;

import com.weddingflow.identity.WorkspaceKind;
import com.weddingflow.identity.WorkspaceRole;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;

/**
 * Response of {@code getMe}, exactly the {@code Me} type of API.md §B1. Optional fields are
 * present with {@code null}, never omitted (API.md §A2), so every property is required in the
 * schema and nullable ones say so.
 */
@Schema(name = "Me")
record Me(
        @Schema(requiredMode = RequiredMode.REQUIRED) MeUser user,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<MeWorkspace> workspaces,
        @Schema(requiredMode = RequiredMode.REQUIRED, description = "Sorted by eventDate, then id")
        List<MeWedding> weddings) {

    @Schema(name = "MeUser")
    record MeUser(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED, types = {"string", "null"}) String email,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean emailVerified,
            @Schema(requiredMode = RequiredMode.REQUIRED, allowableValues = {"en", "he"}) String locale) {
    }

    @Schema(name = "MeWorkspace")
    record MeWorkspace(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String name,
            @Schema(requiredMode = RequiredMode.REQUIRED) WorkspaceKind kind,
            @Schema(requiredMode = RequiredMode.REQUIRED) WorkspaceRole role) {
    }

    @Schema(name = "MeWedding")
    record MeWedding(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String displayName,
            @Schema(requiredMode = RequiredMode.REQUIRED) LocalDate eventDate,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingStatus status,
            @Schema(requiredMode = RequiredMode.REQUIRED) WeddingRole role,
            @Schema(requiredMode = RequiredMode.REQUIRED) boolean inMyWorkspace) {
    }
}
