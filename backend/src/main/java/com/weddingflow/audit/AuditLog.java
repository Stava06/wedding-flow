package com.weddingflow.audit;

/**
 * The audit log (LLD §3.7, HLD §4.2): every module records its security-relevant actions here,
 * synchronously and inside its own transaction, so the entry commits or rolls back with the
 * action it describes. The implementation requires an active transaction
 * ({@code Propagation.MANDATORY}, LLD §7.1): a call outside one fails instead of autocommitting.
 *
 * <p>Append-only: the runtime role can insert but never read, change or delete entries (T12).
 * Entries are removed only by the 24-month retention purge (D-30).
 */
public interface AuditLog {

    /** INSERT only, in the caller's transaction (HLD §4.2). */
    void record(AuditEntry entry);
}
