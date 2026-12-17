package com.weddingflow.audit.internal.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.internal.persistence.AuditRepository;

/**
 * Audit retention (D-30, LLD §4.5): deletes entries older than 24 months through the definer
 * function {@code audit.purge_expired_audit_entries()}, the only way audit rows are removed. The
 * interval is fixed in the function body, so nothing here can move the cutoff (TENANCY §4.3).
 * Set-based and idempotent, so two concurrent runs are harmless (CONCURRENCY §11).
 */
@Service
public class AuditRetention {

    private static final Logger log = LoggerFactory.getLogger(AuditRetention.class);

    private final AuditRepository repository;

    AuditRetention(AuditRepository repository) {
        this.repository = repository;
    }

    /** Returns the number of entries deleted. */
    @Transactional
    public int purgeExpired() {
        int deleted = repository.purgeExpired();
        log.info("Audit purge deleted {} entries older than 24 months", deleted);
        return deleted;
    }
}
