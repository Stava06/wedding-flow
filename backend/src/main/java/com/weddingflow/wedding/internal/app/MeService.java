package com.weddingflow.wedding.internal.app;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.identity.UserProfiles;
import com.weddingflow.identity.Workspaces;
import com.weddingflow.shared.UserId;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * {@code getMe} (IAM-4, API.md §B1). One read-only transaction, so from slice 7.6 every read sees
 * the same {@code app.user_id} context. {@code weddings} are the user's memberships (slice 7.2),
 * sorted by event date, then id; {@code inMyWorkspace} marks those in the personal workspace.
 */
@Service
public class MeService {

    private final CurrentUserProvider currentUser;
    private final UserProfiles profiles;
    private final Workspaces workspaces;
    private final WeddingSql sql;

    MeService(CurrentUserProvider currentUser, UserProfiles profiles, Workspaces workspaces, WeddingSql sql) {
        this.currentUser = currentUser;
        this.profiles = profiles;
        this.workspaces = workspaces;
        this.sql = sql;
    }

    @Transactional(readOnly = true)
    public MeView me() {
        UserId self = currentUser.current().id();
        var profile = profiles.profileOf(self);
        UUID personal = workspaces.personalWorkspaceOf(self).value();
        var weddings = sql.weddingsOf(self.value()).stream()
                .map(w -> new MeView.WeddingOfMe(w.id(), w.displayName(), w.eventDate(), w.status(), w.role(),
                        w.workspaceId().equals(personal)))
                .toList();
        return new MeView(profile, workspaces.workspacesOf(self), weddings);
    }
}
