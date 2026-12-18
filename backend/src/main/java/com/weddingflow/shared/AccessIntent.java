package com.weddingflow.shared;

/**
 * What a wedding-scoped use case is about to do, checked by {@code WeddingAccess.require}
 * (LLD §2.1, §3.2; API.md §B0).
 *
 * <ul>
 *   <li>{@link #READ}: allowed on every status, including the GST-7 export.</li>
 *   <li>{@link #WRITE}: rejected with 409 {@code wedding-archived} on an {@code ARCHIVED}
 *       (WED-4) or {@code CANCELLED} (D-37) wedding.</li>
 *   <li>{@link #DELETE}: privacy and lifecycle duties that must stay possible on a read-only
 *       wedding (wedding deletion, PRV-3 erasure, account deletion). Only the services listed in
 *       LLD §3.2 may pass it (ArchUnit R15).</li>
 *   <li>{@link #MEMBERSHIP}: role changes and leaving (D-47), allowed on every status. Only
 *       {@code MembershipService} may pass it (ArchUnit R15).</li>
 * </ul>
 */
public enum AccessIntent { READ, WRITE, DELETE, MEMBERSHIP }
