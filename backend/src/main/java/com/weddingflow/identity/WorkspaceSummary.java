package com.weddingflow.identity;

import com.weddingflow.shared.WorkspaceId;

/** One workspace of the caller, with the caller's role in it. */
public record WorkspaceSummary(WorkspaceId id, String name, WorkspaceKind kind, WorkspaceRole role) {
}
