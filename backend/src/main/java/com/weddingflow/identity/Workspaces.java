package com.weddingflow.identity;

import java.util.List;

import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WorkspaceId;

/** Workspace queries (LLD §3.1). Only ever for the caller's own user id (RLS-visible from V9). */
public interface Workspaces {

    WorkspaceId personalWorkspaceOf(UserId self);

    /** {@code GET /users/me}: ordered by kind, then name, then id. */
    List<WorkspaceSummary> workspacesOf(UserId self);
}
