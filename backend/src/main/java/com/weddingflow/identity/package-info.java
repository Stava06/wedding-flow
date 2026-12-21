/**
 * User profile, workspace and workspace membership, first-login provisioning, Spring Security
 * configuration (HLD §4.1 #1). Allowed dependencies per HLD §5.1: {@code audit}; plus the shared
 * modules, including the {@code platform::web} named interface (Problem writing).
 */
@ApplicationModule(
        displayName = "Identity",
        allowedDependencies = {"audit", "shared", "platform", "platform :: web", "platform :: ratelimit"})
package com.weddingflow.identity;

import org.springframework.modulith.ApplicationModule;
