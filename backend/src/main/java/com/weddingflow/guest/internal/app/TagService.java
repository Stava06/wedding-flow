package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.internal.domain.Fields;
import com.weddingflow.guest.internal.domain.Tag;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRow;
import com.weddingflow.guest.internal.persistence.TagRepository;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.TagId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Tags (GST-4, API.md §B4). Names are unique per wedding, case-insensitively ({@code uq_tag_name}
 * → 409 {@code name-taken}); at most {@value Tag#MAX_PER_WEDDING} per wedding, counted under the
 * L1 wedding lock so two concurrent creations can't both pass the cap (as for meal options).
 */
@Service
public class TagService {

    private final WeddingAccess access;
    private final GuestSql sql;
    private final TagRepository tags;
    private final Clock clock;

    TagService(WeddingAccess access, GuestSql sql, TagRepository tags, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.tags = tags;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<TagRow> list(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return sql.tags(wedding.value());
    }

    @RetryOnTransientDbError
    @Transactional
    public TagRow create(WeddingId wedding, String name) {
        access.requireUnderWeddingLock(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);         // L1
        String clean = validName(name);
        if (tags.countInWedding(wedding.value()) >= Tag.MAX_PER_WEDDING) {
            throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                    "A wedding can have at most " + Tag.MAX_PER_WEDDING + " tags.");
        }
        UUID id = Ids.newId();
        tags.saveAndFlush(Tag.create(id, wedding.value(), clean, clock.instant()));
        return sql.tag(wedding.value(), id).orElseThrow(GuestProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public TagRow update(WeddingId wedding, TagId id, String name, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Tag tag = tags.findInWedding(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
        GuestProblems.requireVersion(version, tag.version());
        if (name != null && tag.rename(validName(name), clock.instant())) {
            tags.saveAndFlush(tag);
        }
        return sql.tag(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
    }

    /** {@code deleteTag}: the links cascade (intra-module FK). */
    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId wedding, TagId id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.deleteTag(wedding.value(), id.value()) == 0) {
            throw GuestProblems.notFound();
        }
    }

    private static String validName(String raw) {
        FieldErrors errors = new FieldErrors();
        String name = Fields.required(raw, "/name", Fields.TAG_NAME_MAX, errors);
        errors.throwIfAny();
        return name;
    }
}
