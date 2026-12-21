package com.weddingflow.guest.internal.app;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.persistence.GuestRelationSql;
import com.weddingflow.shared.WeddingId;

/** D-116: the relation-type check shared by the guest commands. */
@Component
class GuestRelating {

    private final GuestRelationSql sql;

    GuestRelating(GuestRelationSql sql) {
        this.sql = sql;
    }

    /**
     * The relation type, if any, must be one of this wedding's (else 404, US-02); it is held
     * {@code FOR KEY SHARE} until commit, so a concurrent {@code deleteRelationType} can't remove
     * it before the guest row referencing it is written (CONCURRENCY §7a).
     */
    GuestRelations require(WeddingId wedding, GuestRelations relations) {
        if (relations != null && relations.relationTypeId() != null
                && sql.keyShareRelationType(wedding.value(), relations.relationTypeId()).isEmpty()) {
            throw GuestProblems.notFound();
        }
        return relations;
    }
}
