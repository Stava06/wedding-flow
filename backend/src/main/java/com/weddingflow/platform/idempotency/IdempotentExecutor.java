package com.weddingflow.platform.idempotency;

import java.util.function.Supplier;

import com.weddingflow.shared.WeddingId;

/**
 * The {@code Idempotency-Key} protocol of CONCURRENCY §8 steps 1 and 4 (LLD §2.2, API.md §A6).
 * Joins the caller's transaction ({@code MANDATORY}) and must be its first statement after the
 * access check (L0):
 * <ol>
 *   <li>inserts a placeholder row for {@code (wedding, key)}; a concurrent duplicate blocks on the
 *       primary key until the first transaction ends;</li>
 *   <li>if the row already exists: another user or another fingerprint → 422
 *       {@code idempotency-key-reused}; otherwise the stored response is replayed and
 *       {@code work} doesn't run;</li>
 *   <li>else runs {@code work} and stores its response in the same transaction. A failure rolls
 *       the row back with everything else, so only successes are replayed.</li>
 * </ol>
 * Stored bodies hold ids and counts only, never tokens or PII.
 */
public interface IdempotentExecutor {

    <R> IdempotentOutcome<R> execute(WeddingId wedding, IdempotencyKey key, String endpoint,
                                     RequestFingerprint fingerprint, Class<R> responseType,
                                     Supplier<StoredResponse<R>> work);

    record StoredResponse<R>(int status, R body) {
    }

    sealed interface IdempotentOutcome<R> {

        StoredResponse<R> response();

        record Executed<R>(StoredResponse<R> response) implements IdempotentOutcome<R> {
        }

        record Replayed<R>(StoredResponse<R> response) implements IdempotentOutcome<R> {
        }
    }
}
