/**
 * Platform infrastructure (HLD §4.1, LLD §2.2): tenancy hook, transaction helpers, idempotency,
 * Problem Details, crypto, event-registry housekeeping. Declared a shared module in
 * {@code @Modulithic}; may use only {@code shared}, never a business module.
 */
@ApplicationModule(
        displayName = "Platform",
        allowedDependencies = {"shared"})
package com.weddingflow.platform;

import org.springframework.modulith.ApplicationModule;
