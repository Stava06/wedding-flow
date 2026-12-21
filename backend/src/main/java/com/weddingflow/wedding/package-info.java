/**
 * Wedding aggregate and lifecycle, meal options, wedding membership and co-owner invites, the
 * tenant access guard (HLD §4.1 #2). Allowed dependencies per HLD §5.1: {@code identity},
 * {@code notification}, {@code audit}. Also hosts {@code GET /api/v1/users/me} (LLD §3.2), because the
 * response lists the user's weddings and {@code identity} sits below {@code wedding}.
 */
@ApplicationModule(
        displayName = "Wedding",
        allowedDependencies = {"identity", "notification", "audit", "shared", "platform", "platform :: web", "platform :: tx", "platform :: crypto", "platform :: ratelimit"})
package com.weddingflow.wedding;

import org.springframework.modulith.ApplicationModule;
