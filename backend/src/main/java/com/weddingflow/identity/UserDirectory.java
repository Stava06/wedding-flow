package com.weddingflow.identity;

import java.util.Map;
import java.util.Set;

import com.weddingflow.shared.UserId;

/**
 * Profiles of other users, for member lists (LLD §3.1). Callers pass only ids they already
 * hold through an authorized relation (the members of a wedding the caller belongs to); never a
 * client-supplied id. Unknown ids are absent from the result.
 */
public interface UserDirectory {

    Map<UserId, UserSummary> summaries(Set<UserId> ids);
}
