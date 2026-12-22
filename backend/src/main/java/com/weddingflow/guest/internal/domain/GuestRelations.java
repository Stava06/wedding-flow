package com.weddingflow.guest.internal.domain;

import java.util.UUID;

import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;

/**
 * D-116: a guest's side, relation and closeness. The relation is either a built-in one
 * ({@code relation}) or an owner-defined type of the wedding ({@code relationTypeId}), never both
 * (V19 {@code ck_guest_relation_one}). Every part may be {@code null} (not set).
 */
public record GuestRelations(GuestSide side, RelationCategory relation, UUID relationTypeId, Closeness closeness) {

    public static final GuestRelations NONE = new GuestRelations(null, null, null, null);

    public GuestRelations {
        if (relation != null && relationTypeId != null) {
            throw new IllegalArgumentException("a built-in relation and a relation type at once");
        }
    }
}
