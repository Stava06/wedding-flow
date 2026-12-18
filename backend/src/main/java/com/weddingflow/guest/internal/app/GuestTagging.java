package com.weddingflow.guest.internal.app;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.WeddingId;

/** Shared tag-id checks of the guest commands. */
@Component
class GuestTagging {

    private final GuestSql sql;

    GuestTagging(GuestSql sql) {
        this.sql = sql;
    }

    /**
     * Every id must be a tag of this wedding (else 404, US-02); the tags are held
     * {@code FOR KEY SHARE} until commit, so a concurrent {@code deleteTag} can't remove one
     * before the links are inserted.
     */
    Set<UUID> requireTags(WeddingId wedding, Collection<UUID> tagIds) {
        Set<UUID> wanted = new HashSet<>(tagIds);
        if (wanted.isEmpty()) {
            return wanted;
        }
        if (sql.keyShareTags(wedding.value(), wanted).size() != wanted.size()) {
            throw GuestProblems.notFound();
        }
        return wanted;
    }
}
