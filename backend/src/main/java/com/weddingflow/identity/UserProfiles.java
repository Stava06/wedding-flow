package com.weddingflow.identity;

import com.weddingflow.shared.UserId;

/**
 * Read access to the caller's own profile. Addition to LLD §3.1 (slice 7.1): {@code GET /users/me}
 * returns {@code email} and {@code emailVerified}, which neither {@code CurrentUser} nor
 * {@code UserDirectory.summaries} carry.
 */
public interface UserProfiles {

    /** Only the caller's own profile; never called with a client-supplied id. */
    UserProfile profileOf(UserId self);
}
