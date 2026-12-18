package com.weddingflow.wedding;

import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;

/**
 * The tenant access guard (LLD §3.2, IAM-5). Called as the <b>first statement inside</b> every
 * wedding-scoped use case's transaction (LLD §7.1; it requires one): checks the signed-in user's
 * membership and role, and the wedding's status against the intent, then binds the wedding as the
 * tenant context ({@code app.wedding_id}).
 *
 * <ul>
 *   <li>not a member → 404 {@code not-found} (the wedding's existence isn't revealed);</li>
 *   <li>role below {@code minRole} → 403 {@code forbidden} ({@code code = ROLE});</li>
 *   <li>{@link AccessIntent#WRITE} on an {@code ARCHIVED} or {@code CANCELLED} wedding → 409
 *       {@code wedding-archived}.</li>
 * </ul>
 */
public interface WeddingAccess {

    WeddingContext require(WeddingId wedding, WeddingRole minRole, AccessIntent intent);

    /**
     * {@link #require}, then L1 {@code FOR NO KEY UPDATE} on the wedding row, and for
     * {@link AccessIntent#WRITE} the status re-checked under the lock (a cancel or archive that
     * committed while waiting → 409 {@code wedding-archived}). For per-wedding caps counted by
     * another module (tags, GST-4): concurrent creations serialize on L1, the way meal options do
     * inside {@code wedding} (CONCURRENCY §0.2). Taking L1 first keeps the lock order.
     */
    WeddingContext requireUnderWeddingLock(WeddingId wedding, WeddingRole minRole, AccessIntent intent);
}
