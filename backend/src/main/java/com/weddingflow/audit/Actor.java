package com.weddingflow.audit;

import java.util.Objects;
import java.util.regex.Pattern;

import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.UserId;

/**
 * Who performed an audited action (LLD §3.7). Stored as {@code actor_kind} plus, for a user, the
 * pseudonymous {@code actor_user_id} (no FK, kept after account deletion, PRV-4). A guest link's
 * invitation id and a job's name go into the entry's {@code details.actor}.
 */
public sealed interface Actor {

    /** A signed-in user. */
    record User(UserId id) implements Actor {
        public User {
            Objects.requireNonNull(id, "id");
        }
    }

    /** A guest acting through an invitation link (RSVP). */
    record GuestLink(InvitationId invitation) implements Actor {
        public GuestLink {
            Objects.requireNonNull(invitation, "invitation");
        }
    }

    /**
     * A scheduled job or other system process. {@code job} is a short kebab-case name such as
     * {@code "wedding-lifecycle"}, never free text.
     */
    record System(String job) implements Actor {

        private static final Pattern JOB = Pattern.compile("[a-z][a-z0-9-]{0,63}");

        public System {
            Objects.requireNonNull(job, "job");
            if (!JOB.matcher(job).matches()) {
                throw new IllegalArgumentException("job must match " + JOB.pattern());
            }
        }
    }
}
