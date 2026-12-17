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
}
