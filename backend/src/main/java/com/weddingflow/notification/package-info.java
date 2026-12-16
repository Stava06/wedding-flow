/**
 * Email queue (outbox), attempts and backoff, transports, the {@code EmailContentProvider} SPI
 * (HLD §4.1 #6). Depends on no business module (HLD §5.1).
 */
@ApplicationModule(
        displayName = "Notification",
        allowedDependencies = {"shared", "platform"})
package com.weddingflow.notification;

import org.springframework.modulith.ApplicationModule;
