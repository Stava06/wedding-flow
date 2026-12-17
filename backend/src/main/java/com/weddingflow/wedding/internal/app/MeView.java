package com.weddingflow.wedding.internal.app;

import java.util.List;

import com.weddingflow.identity.UserProfile;
import com.weddingflow.identity.WorkspaceSummary;

/** What {@code GET /users/me} shows: the profile, the workspaces and the accessible weddings. */
public record MeView(UserProfile profile, List<WorkspaceSummary> workspaces, List<WeddingOfMe> weddings) {

    /** A wedding the user is a member of. Populated from slice 7.2, which adds {@code wedding_member}. */
    public record WeddingOfMe(java.util.UUID id, String displayName, java.time.LocalDate eventDate,
                              com.weddingflow.shared.WeddingStatus status, com.weddingflow.shared.WeddingRole role,
                              boolean inMyWorkspace) {
    }
}
