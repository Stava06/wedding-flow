package com.weddingflow.platform.tenancy;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.MDC;

/**
 * Thread-local storage of the current tenant values. Kept separate from
 * {@link DefaultTenantContext} so that the JPA dialect (created while the
 * {@code EntityManagerFactory} is built) needs no database beans.
 *
 * <p>The wedding is mirrored into the logging MDC as {@value #MDC_WEDDING}, so every log line
 * written while a wedding is bound names its tenant (an id, never a name; OPERATIONS §7). Every
 * change of the wedding goes through {@link #setWedding}, so the MDC follows binds, restores and
 * {@code clear()} exactly. The user id is not put in the MDC.
 */
final class TenantHolder {

    static final String MDC_WEDDING = "weddingId";

    private static final ThreadLocal<UUID> USER = new ThreadLocal<>();
    private static final ThreadLocal<UUID> WEDDING = new ThreadLocal<>();

    private TenantHolder() {
    }

    static Optional<UUID> user() {
        return Optional.ofNullable(USER.get());
    }

    static Optional<UUID> wedding() {
        return Optional.ofNullable(WEDDING.get());
    }

    static void setUser(UUID value) {
        set(USER, value);
    }

    static void setWedding(UUID value) {
        set(WEDDING, value);
        if (value == null) {
            MDC.remove(MDC_WEDDING);
        } else {
            MDC.put(MDC_WEDDING, value.toString());
        }
    }

    private static void set(ThreadLocal<UUID> local, UUID value) {
        if (value == null) {
            local.remove();
        } else {
            local.set(value);
        }
    }
}
