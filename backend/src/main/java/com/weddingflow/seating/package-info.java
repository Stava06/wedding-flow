/**
 * Seating plan, tables, assignments and attention flags (HLD §4.1 #5; slice 7.8). Allowed
 * dependencies per HLD §5.1: {@code guest}, {@code invitation}, {@code wedding}, {@code audit}.
 * Public API: {@link com.weddingflow.seating.SeatingQueries}; it also provides the guest list's
 * {@code SEATING} facet and reacts to {@code GuestDeleted}, {@code GuestSeatRequirementChanged} and
 * {@code WeddingDeleted} (LLD §4.2) and, durably, to {@code RsvpSubmitted} (D-15). Publishes no events.
 */
@ApplicationModule(
        displayName = "Seating",
        allowedDependencies = {"guest", "invitation", "wedding", "audit", "shared", "platform", "platform :: tx",
                "platform :: web", "platform :: ratelimit"})
package com.weddingflow.seating;

import org.springframework.modulith.ApplicationModule;
