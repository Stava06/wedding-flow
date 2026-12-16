package com.weddingflow.wedding.internal.app;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.identity.UserProfiles;
import com.weddingflow.identity.Workspaces;
import com.weddingflow.shared.UserId;

/**
 * {@code getMe} (IAM-4, API.md §B1). One read-only transaction, so from slice 7.6 every read sees
 * the same {@code app.user_id} context. Slice 7.1 has no wedding tables yet: {@code weddings} is
 * empty until slice 7.2 adds memberships.
 */
@Service
public class MeService {

    private final CurrentUserProvider currentUser;
    private final UserProfiles profiles;
    private final Workspaces workspaces;

    MeService(CurrentUserProvider currentUser, UserProfiles profiles, Workspaces workspaces) {
        this.currentUser = currentUser;
        this.profiles = profiles;
        this.workspaces = workspaces;
    }

    @Transactional(readOnly = true)
    public MeView me() {
        UserId self = currentUser.current().id();
        return new MeView(profiles.profileOf(self), workspaces.workspacesOf(self), List.of());
    }
}
