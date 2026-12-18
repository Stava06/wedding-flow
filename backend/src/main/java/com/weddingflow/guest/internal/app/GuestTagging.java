package com.weddingflow.guest.internal.app;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.domain.Tag;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.WeddingId;

/** Shared tag-id checks of the guest commands. */
@Component
class GuestTagging {

    private final GuestSql sql;

    GuestTagging(GuestSql sql) {
        this.sql = sql;
    }

    /**
     * A list of tag ids in a request ({@code tagIds}, {@code addTagIds}, {@code removeTagIds}):
     * at most {@value Tag#MAX_PER_WEDDING} items (a wedding has no more tags than that) and no
     * {@code null} item ({@code REQUIRED} at {@code pointer/i}). {@code null} means "none".
     */
    static void checkIds(List<UUID> tagIds, String pointer, FieldErrors errors) {
        if (tagIds == null) {
            return;
        }
        if (tagIds.size() > Tag.MAX_PER_WEDDING) {
            errors.add(pointer, FieldErrorCode.TOO_MANY_ITEMS);
            return;
        }
        for (int i = 0; i < tagIds.size(); i++) {
            if (tagIds.get(i) == null) {
                errors.add(pointer + "/" + i, FieldErrorCode.REQUIRED);
            }
        }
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
