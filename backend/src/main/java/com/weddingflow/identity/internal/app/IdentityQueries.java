package com.weddingflow.identity.internal.app;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.identity.UserProfile;
import com.weddingflow.identity.UserProfiles;
import com.weddingflow.identity.WorkspaceSummary;
import com.weddingflow.identity.Workspaces;
import com.weddingflow.identity.internal.persistence.IdentityRepository;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WorkspaceId;

/** Implements the read side of the identity API ({@link Workspaces}, {@link UserProfiles}). */
@Service
class IdentityQueries implements Workspaces, UserProfiles {

    private final IdentityRepository repository;

    IdentityQueries(IdentityRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public WorkspaceId personalWorkspaceOf(UserId self) {
        return repository.findPersonalWorkspaceId(self.value())
                .map(WorkspaceId::new)
                .orElseThrow(IdentityQueries::accountGone);
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkspaceSummary> workspacesOf(UserId self) {
        return repository.findWorkspacesOf(self.value());
    }

    @Override
    @Transactional(readOnly = true)
    public UserProfile profileOf(UserId self) {
        return repository.findProfile(self.value()).orElseThrow(IdentityQueries::accountGone);
    }

    /** The session's user no longer exists (deleted meanwhile): the session is worthless. */
    private static DomainProblem accountGone() {
        return new DomainProblem(ProblemType.UNAUTHENTICATED, "Sign-in required.");
    }
}
