/**
 * Read-only composition of other modules' query APIs: dashboard, guest-list export and the seating-chart
 * export (SEAT-10); owns no
 * tables (HLD §4.1 #8). Allowed dependencies per HLD §5.1: {@code wedding}, {@code guest},
 * {@code invitation}, {@code seating}, {@code audit}.
 */
@ApplicationModule(
        displayName = "Dashboard",
        allowedDependencies = {"wedding", "guest", "invitation", "seating", "audit", "shared", "platform",
                "platform :: web", "platform :: tx", "platform :: ratelimit"})
package com.weddingflow.dashboard;

import org.springframework.modulith.ApplicationModule;
