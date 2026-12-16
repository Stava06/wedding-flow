/**
 * Seating plan, tables, assignments and attention flags (HLD §4.1 #5). Allowed dependencies per
 * HLD §5.1: {@code guest}, {@code invitation}, {@code wedding}, {@code audit}.
 */
@ApplicationModule(
        displayName = "Seating",
        allowedDependencies = {"guest", "invitation", "wedding", "audit", "shared", "platform"})
package com.weddingflow.seating;

import org.springframework.modulith.ApplicationModule;
