package com.weddingflow.wedding.internal.domain;

import java.util.Map;
import java.util.Optional;

import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;

/**
 * The decision of {@code WeddingAccess.require} (LLD §3.2, API.md §B0), as a pure function:
 * <ol>
 *   <li>not a member → 404 {@code not-found} (IAM-5: existence isn't revealed);</li>
 *   <li>role below {@code minRole} → 403 {@code forbidden}, code {@code ROLE};</li>
 *   <li>{@code WRITE} on an {@code ARCHIVED} (WED-4) or {@code CANCELLED} (D-37) wedding → 409
 *       {@code wedding-archived}. {@code READ}, {@code DELETE} and {@code MEMBERSHIP} (D-47) pass on
 *       every status.</li>
 * </ol>
 */
public final class AccessPolicy {

    private AccessPolicy() {
    }

    public static Optional<DomainProblem> check(Optional<WeddingRole> membership, WeddingStatus status,
                                                WeddingRole minRole, AccessIntent intent) {
        if (membership.isEmpty()) {
            return Optional.of(notFound());
        }
        if (!membership.get().atLeast(minRole)) {
            return Optional.of(new DomainProblem(ProblemType.FORBIDDEN, "Your role doesn't allow this action.",
                    Map.of("code", "ROLE", "requiredRole", minRole.name())));
        }
        if (intent == AccessIntent.WRITE && status.isReadOnly()) {
            return Optional.of(readOnly(status));
        }
        return Optional.empty();
    }

    public static DomainProblem notFound() {
        return new DomainProblem(ProblemType.NOT_FOUND, "Not found.");
    }

    public static DomainProblem readOnly(WeddingStatus status) {
        return new DomainProblem(ProblemType.WEDDING_ARCHIVED, "The wedding is read-only.",
                Map.of("weddingStatus", status.name()));
    }
}
