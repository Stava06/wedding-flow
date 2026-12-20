package com.weddingflow.wedding;

import java.util.Optional;

import com.weddingflow.shared.WeddingId;

/**
 * Read API of the {@code wedding} module for other modules (LLD §3.2). Joins the caller's
 * transaction and reads only the given wedding, which must be the one bound in
 * {@code TenantContext}. Grows with its consumers (the rest of LLD §3.2's list arrives with
 * slices 7.5 and 7.8).
 */
public interface WeddingQueries {

    /** Empty when the wedding doesn't exist (deleted). */
    Optional<PublicWeddingDetails> publicDetails(WeddingId wedding);
}
