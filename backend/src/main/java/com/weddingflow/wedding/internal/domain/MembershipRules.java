package com.weddingflow.wedding.internal.domain;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;

/**
 * The last-owner rules of CONCURRENCY §12 as amended by D-47, evaluated under the L1 lock:
 * <ul>
 *   <li>demoting the last {@code OWNER} is refused on every status;</li>
 *   <li>removing (or leaving as) the last {@code OWNER} is refused, except that on a read-only
 *       ({@code ARCHIVED}/{@code CANCELLED}) wedding the last owner may remove <em>themselves</em>
 *       (D-47). Removing someone else who is the last owner is never exempt.</li>
 * </ul>
 */
public final class MembershipRules {

    private MembershipRules() {
    }

    public static Optional<DomainProblem> checkRoleChange(WeddingRole current, WeddingRole requested, long owners,
                                                          UUID weddingId, String weddingName) {
        if (current == WeddingRole.OWNER && requested != WeddingRole.OWNER && owners <= 1) {
            return Optional.of(lastOwner(weddingId, weddingName));
        }
        return Optional.empty();
    }

    /**
     * @param selfLeave whether the actor is removing their own membership; only then does the
     *                  read-only exemption apply
     */
    public static Optional<DomainProblem> checkRemoval(WeddingRole current, long owners, WeddingStatus status,
                                                       boolean selfLeave, UUID weddingId, String weddingName) {
        if (current == WeddingRole.OWNER && owners <= 1 && !(selfLeave && status.isReadOnly())) {
            return Optional.of(lastOwner(weddingId, weddingName));
        }
        return Optional.empty();
    }

    /** The higher of two roles: an existing member accepting an invite keeps the higher one (LLD §5.4). */
    public static WeddingRole higher(WeddingRole a, WeddingRole b) {
        return a.atLeast(b) ? a : b;
    }

    private static DomainProblem lastOwner(UUID weddingId, String weddingName) {
        return new DomainProblem(ProblemType.LAST_OWNER, "A wedding needs at least one owner.",
                Map.of("weddingId", weddingId.toString(), "weddingName", weddingName));
    }
}
