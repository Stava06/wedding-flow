/**
 * Households, guests, tags, CSV import, plus-ones, guest erasure (HLD §4.1 #3). Allowed
 * dependencies per HLD §5.1: {@code wedding}, {@code audit}.
 */
@ApplicationModule(
        displayName = "Guest",
        allowedDependencies = {"wedding", "audit", "shared", "platform", "platform :: web", "platform :: tx",
                "platform :: idempotency", "platform :: ratelimit"})
package com.weddingflow.guest;

import org.springframework.modulith.ApplicationModule;
