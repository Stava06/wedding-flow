/**
 * Shared kernel (HLD §4.1 #0, LLD §2.1): typed ids, {@code WeddingContext}, {@code TenantContext},
 * Problem types, pagination. Value types only: no Spring beans with business logic, no JPA types.
 * Declared a shared module in {@code @Modulithic}; depends on nothing.
 */
@ApplicationModule(
        displayName = "Shared kernel",
        allowedDependencies = {})
package com.weddingflow.shared;

import org.springframework.modulith.ApplicationModule;
