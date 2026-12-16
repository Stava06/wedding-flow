/**
 * User profile, workspace and workspace membership, first-login provisioning, Spring Security
 * configuration (HLD §4.1 #1). Allowed dependencies per HLD §5.1: {@code audit}.
 */
@ApplicationModule(
        displayName = "Identity",
        allowedDependencies = {"audit", "shared", "platform"})
package com.weddingflow.identity;

import org.springframework.modulith.ApplicationModule;
