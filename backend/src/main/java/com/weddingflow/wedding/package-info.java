/**
 * Wedding aggregate and lifecycle, meal options, wedding membership and co-owner invites, the
 * tenant access guard (HLD §4.1 #2). Allowed dependencies per HLD §5.1: {@code identity},
 * {@code notification}, {@code audit}.
 */
@ApplicationModule(
        displayName = "Wedding",
        allowedDependencies = {"identity", "notification", "audit", "shared", "platform"})
package com.weddingflow.wedding;

import org.springframework.modulith.ApplicationModule;
