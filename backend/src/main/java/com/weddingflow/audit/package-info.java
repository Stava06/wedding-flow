/**
 * Append-only audit log, written synchronously in the caller's transaction (HLD §4.1 #7). Depends
 * on no business module (HLD §5.1); uses the {@code platform::web} named interface for the
 * request trace id that becomes an entry's correlation id.
 */
@ApplicationModule(
        displayName = "Audit",
        allowedDependencies = {"shared", "platform", "platform :: web"})
package com.weddingflow.audit;

import org.springframework.modulith.ApplicationModule;
