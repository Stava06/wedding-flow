package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.MealOptionId;
import com.weddingflow.shared.TextInput;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.domain.MealOption;
import com.weddingflow.wedding.internal.persistence.MealOptionRepository;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * Meal options (WED-5, API.md §B3). Active names are unique per wedding, case-insensitively (a
 * duplicate → 409 {@code name-taken} from the unique index); "deleting" retires. At most
 * {@value MealOption#MAX_ACTIVE_PER_WEDDING} active options: creation counts them under the L1
 * wedding lock, so two concurrent creations can't both pass the cap.
 */
@Service
public class MealOptionService {

    private final WeddingAccess access;
    private final WeddingSql sql;
    private final MealOptionRepository options;
    private final Clock clock;

    MealOptionService(WeddingAccess access, WeddingSql sql, MealOptionRepository options, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.options = options;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<MealOptionView> list(WeddingId wedding, boolean includeRetired) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        List<MealOption> found = includeRetired ? options.listAll(wedding.value()) : options.listActive(wedding.value());
        return found.stream().map(MealOptionView::of).toList();
    }

    @RetryOnTransientDbError
    @Transactional
    public MealOptionView create(WeddingId wedding, String name, OptionalInt sortOrder) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        String clean = validName(name);
        int order = sortOrder.orElse(0);
        validSortOrder(order);
        WeddingSql.LockedWedding locked = sql.lockForUpdate(wedding.value())
                .orElseThrow(AccessPolicy::notFound);                                      // L1
        // The guard ran before L1: a cancel or archive that committed while we waited makes it stale.
        if (locked.status().isReadOnly()) {
            throw AccessPolicy.readOnly(locked.status());
        }
        if (options.countActive(wedding.value()) >= MealOption.MAX_ACTIVE_PER_WEDDING) {
            throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                    "A wedding can have at most " + MealOption.MAX_ACTIVE_PER_WEDDING + " active meal options.");
        }
        MealOption option = options.saveAndFlush(MealOption.create(Ids.newId(), wedding.value(), clean, order,
                clock.instant()));
        return MealOptionView.of(option);
    }

    @RetryOnTransientDbError
    @Transactional
    public MealOptionView update(WeddingId wedding, MealOptionId id, Optional<String> name, OptionalInt sortOrder,
                                 long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        MealOption option = options.findInWedding(wedding.value(), id.value()).orElseThrow(AccessPolicy::notFound);
        Versions.require(version, option.version());
        Instant now = clock.instant();
        String newName = name.map(MealOptionService::validName).orElse(null);
        if (sortOrder.isPresent()) {
            validSortOrder(sortOrder.getAsInt());
        }
        boolean changed = false;
        if (newName != null && !newName.equals(option.name())) {
            option.rename(newName, now);
            changed = true;
        }
        if (sortOrder.isPresent() && sortOrder.getAsInt() != option.sortOrder()) {
            option.reorder(sortOrder.getAsInt(), now);
            changed = true;
        }
        if (changed) {
            options.saveAndFlush(option);
        }
        return MealOptionView.of(option);
    }

    /** {@code retireMealOption}: idempotent; existing answers and DSH-2 totals keep the option. */
    @RetryOnTransientDbError
    @Transactional
    public void retire(WeddingId wedding, MealOptionId id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        MealOption option = options.findInWedding(wedding.value(), id.value()).orElseThrow(AccessPolicy::notFound);
        if (option.retire(clock.instant())) {
            options.saveAndFlush(option);
        }
    }

    private static String validName(String raw) {
        String name = TextInput.normalize(raw);
        if (name == null || name.isEmpty()) {
            throw FieldErrors.single("/name", FieldErrorCode.REQUIRED, "A name is required.");
        }
        if (name.codePointCount(0, name.length()) > 100) {
            throw FieldErrors.single("/name", FieldErrorCode.TOO_LONG, "The name is too long.");
        }
        if (TextInput.hasForbiddenControlCharacters(name, false)) {
            throw FieldErrors.single("/name", FieldErrorCode.INVALID_CHARACTERS,
                    "The name contains control characters.");
        }
        return name;
    }

    private static void validSortOrder(int sortOrder) {
        if (sortOrder < 0 || sortOrder > 1000) {
            throw FieldErrors.single("/sortOrder", FieldErrorCode.OUT_OF_RANGE,
                    "sortOrder must be between 0 and 1000.");
        }
    }
}
