package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.HouseholdCreated;
import com.weddingflow.guest.internal.domain.Guest;
import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.domain.Household;
import com.weddingflow.guest.internal.domain.HouseholdFields;
import com.weddingflow.guest.internal.persistence.GuestRepository;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.HouseholdRepository;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.idempotency.IdempotentExecutor;
import com.weddingflow.platform.idempotency.IdempotentExecutor.StoredResponse;
import com.weddingflow.platform.idempotency.RequestFingerprint;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * {@code bulkCreateSoloGuests} (D-119, "Add from contacts", API.md §B4): up to {@value #MAX_GUESTS}
 * people, each a solo guest (D-112), in one transaction: all or nothing. Each person gets a
 * household of one named after them ("First Last"), with their email and phone as its contact, its
 * invitation ({@link HouseholdCreated}, D-34), the guest (origin {@code MANUAL}: the couple picked
 * each contact), their relation (D-116) and tags.
 *
 * <p>{@code Idempotency-Key} is required (D-33): a retry after a network error replays the stored
 * ids instead of adding everyone twice. The stored body holds ids only, never names, emails or
 * phones (API.md §A6). The W7 token (per user) is taken inside the idempotent execution, so a
 * replay is free, like W2.
 */
@Service
public class SoloGuestBatchService {

    /** API.md §B4: at most 200 people per request. */
    public static final int MAX_GUESTS = 200;
    static final String ROUTE = "/api/v1/weddings/{weddingId}/guests/bulk-create";

    /** One created person, in request order. */
    public record Created(UUID guestId, UUID householdId) {
    }

    public record Result(List<Created> created) {
    }

    private final WeddingAccess access;
    private final GuestSql sql;
    private final HouseholdRepository households;
    private final GuestRepository guests;
    private final GuestTagging tagging;
    private final GuestRelating relating;
    private final IdempotentExecutor idempotency;
    private final ApplicationEventPublisher events;
    private final RateLimiter limits;
    private final JsonMapper json;
    private final Clock clock;

    SoloGuestBatchService(WeddingAccess access, GuestSql sql, HouseholdRepository households, GuestRepository guests,
                          GuestTagging tagging, GuestRelating relating, IdempotentExecutor idempotency,
                          ApplicationEventPublisher events, RateLimiter limits, JsonMapper json, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.households = households;
        this.guests = guests;
        this.tagging = tagging;
        this.relating = relating;
        this.idempotency = idempotency;
        this.events = events;
        this.limits = limits;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Validates every person first ({@code /guests/<i>/<field>} pointers, like
     * {@code createHousehold}), then runs under the key. The tenant is the path's wedding, checked
     * against the caller's membership ({@code EDITOR}+ on a writable wedding); ids in the body
     * (tags, relation types) must belong to it (404 otherwise).
     */
    @RetryOnTransientDbError
    @Transactional
    public Result create(WeddingId wedding, IdempotencyKey key, List<GuestInput> people) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        FieldErrors errors = new FieldErrors();
        if (people == null || people.isEmpty()) {
            throw FieldErrors.single("/guests", FieldErrorCode.TOO_FEW_ITEMS, "Add at least one person.");
        }
        if (people.size() > MAX_GUESTS) {
            throw FieldErrors.single("/guests", FieldErrorCode.TOO_MANY_ITEMS,
                    "At most " + MAX_GUESTS + " people per request.");
        }
        List<GuestFields> fields = new ArrayList<>();
        List<Integer> allowances = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) {
            String prefix = "/guests/" + i;
            GuestFields f = GuestService.fields(people.get(i), prefix, errors);
            fields.add(f);
            allowances.add(GuestService.plusOneAllowance(people.get(i).plusOneAllowance(), 0, f, GuestOrigin.MANUAL,
                    prefix, errors));
        }
        errors.throwIfAny();
        String canonical = json.writeValueAsString(people);
        return idempotency.execute(wedding, key, "POST " + ROUTE, RequestFingerprint.of("POST", ROUTE, canonical),
                        Result.class, () -> new StoredResponse<>(200, doCreate(ctx, people, fields, allowances)))
                .response().body();
    }

    private Result doCreate(WeddingContext ctx, List<GuestInput> people, List<GuestFields> fields,
                            List<Integer> allowances) {
        WeddingId wedding = ctx.weddingId();
        Set<UUID> allTags = new HashSet<>();
        List<GuestRelations> requested = new ArrayList<>(people.size());
        for (GuestInput person : people) {
            if (person.tagIds() != null) {
                allTags.addAll(person.tagIds());
            }
            requested.add(person.relations());
        }
        tagging.requireTags(wedding, allTags);
        List<GuestRelations> relations = relating.requireAll(wedding, requested);              // D-116
        // W7 is taken only once the request's tags and relation types are known to be this
        // wedding's: the limiter isn't transactional, so a 404 here would otherwise still spend a token.
        limits.consume(RateLimit.W7, ctx.userId().value().toString());

        Instant now = clock.instant();
        List<Created> created = new ArrayList<>();
        List<Household> newHouseholds = new ArrayList<>();
        List<Guest> newGuests = new ArrayList<>();
        for (int i = 0; i < people.size(); i++) {
            GuestFields f = fields.get(i);
            // The household's own checks can't fail where the guest's passed: the name is derived
            // and cut to fit, and the contact email and phone are the guest's, already validated.
            FieldErrors householdErrors = new FieldErrors();
            HouseholdFields household = HouseholdFields.of(HouseholdFields.nameFor(f.firstName(), f.lastName()),
                    f.email(), f.phone(), 0, null, "/guests/" + i, householdErrors);
            householdErrors.throwIfAny();
            UUID householdId = Ids.newId();
            UUID guestId = Ids.newId();
            newHouseholds.add(Household.create(householdId, wedding.value(), household, now));
            Guest guest = Guest.create(guestId, wedding.value(), householdId, f, GuestOrigin.MANUAL,
                    allowances.get(i), null, now);
            if (relations.get(i) != null) {                                                      // D-116
                guest.updateRelations(relations.get(i), now);
            }
            newGuests.add(guest);
            created.add(new Created(guestId, householdId));
        }
        households.saveAll(newHouseholds);
        households.flush();
        for (Household h : newHouseholds) {
            events.publishEvent(new HouseholdCreated(wedding, HouseholdId.of(h.id()), now));
        }
        guests.saveAll(newGuests);
        guests.flush();
        for (int i = 0; i < people.size(); i++) {
            List<UUID> tags = people.get(i).tagIds();
            if (tags != null && !tags.isEmpty()) {
                sql.addTags(wedding.value(), List.of(created.get(i).guestId()), tags);
            }
        }
        return new Result(List.copyOf(created));
    }
}
