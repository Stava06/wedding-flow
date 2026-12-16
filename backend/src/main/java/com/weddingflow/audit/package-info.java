/**
 * Append-only audit log, written synchronously in the caller's transaction (HLD §4.1 #7). Depends
 * on no business module (HLD §5.1).
 */
@ApplicationModule(
        displayName = "Audit",
        allowedDependencies = {"shared", "platform"})
package com.weddingflow.audit;

import org.springframework.modulith.ApplicationModule;
