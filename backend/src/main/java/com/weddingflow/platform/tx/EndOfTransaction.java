package com.weddingflow.platform.tx;

/**
 * The end-of-transaction phase for in-transaction listeners (LLD §4.2, §7.4, D-35): actions run
 * after the producer has finished and before commit, sorted by {@code (order, registration
 * sequence)}. Each action runs bound to the wedding that was bound when it was registered. Pending
 * JPA changes are flushed first, so the producer's row locks are taken before any action runs.
 * Requires an active transaction; an exception rolls the transaction back.
 */
public interface EndOfTransaction {

    void run(int order, Runnable action);
}
