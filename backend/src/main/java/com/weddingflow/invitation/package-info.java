/**
 * Invitations, tokens, delivery state and the public RSVP (HLD §4.1 #4; RSVP is merged into this
 * module, HLD §4.2). Allowed dependencies per HLD §5.1: {@code guest}, {@code wedding},
 * {@code notification}, {@code audit}.
 */
@ApplicationModule(
        displayName = "Invitation",
        allowedDependencies = {"guest", "wedding", "notification", "audit", "shared", "platform", "platform :: tx",
                "platform :: web", "platform :: idempotency", "platform :: crypto", "platform :: ratelimit"})
package com.weddingflow.invitation;

import org.springframework.modulith.ApplicationModule;
