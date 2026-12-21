package com.weddingflow.guest.internal.app;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.HouseholdCreated;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.domain.Guest;
import com.weddingflow.guest.internal.domain.Household;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.domain.RelationType;
import com.weddingflow.guest.internal.domain.Tag;
import com.weddingflow.guest.internal.importing.ImportCsv;
import com.weddingflow.guest.internal.importing.ImportPlan;
import com.weddingflow.guest.internal.importing.ImportPlan.PlannedHousehold;
import com.weddingflow.guest.internal.importing.ImportPreview;
import com.weddingflow.guest.internal.importing.ImportRowValidator;
import com.weddingflow.guest.internal.importing.ImportRowValidator.ImportedGuest;
import com.weddingflow.guest.internal.persistence.GuestImportSql;
import com.weddingflow.guest.internal.persistence.GuestImportSql.BatchRow;
import com.weddingflow.guest.internal.persistence.GuestImportSql.Name;
import com.weddingflow.guest.internal.persistence.GuestRepository;
import com.weddingflow.guest.internal.persistence.HouseholdRepository;
import com.weddingflow.guest.internal.persistence.GuestRelationSql;
import com.weddingflow.guest.internal.persistence.RelationTypeRepository;
import com.weddingflow.guest.internal.persistence.TagRepository;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.idempotency.IdempotentExecutor;
import com.weddingflow.platform.idempotency.IdempotentExecutor.StoredResponse;
import com.weddingflow.platform.idempotency.RequestFingerprint;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * CSV import (GST-5, GST-6, US-03; API.md §B5, LLD §5.5, §6.2). {@code EDITOR}+ for every
 * operation, reads included, because the preview is raw PII. The upload is parsed, validated
 * and stored as a preview for 24 h; nothing is created until the commit, which runs in one
 * transaction (all-or-nothing, CONCURRENCY §9): {@code Idempotency-Key} (L0), the batch
 * {@code FOR UPDATE} (L0), the wedding (L1, only when the file has tags, for the tag cap), then
 * new households with their {@link HouseholdCreated} (the invitation, D-34), guests and tag links.
 */
@Service
public class ImportService {

    static final String COMMIT_ROUTE = "/api/v1/weddings/{weddingId}/imports/{importId}/commit";
    static final String IMPORT_BATCH = "IMPORT_BATCH";
    /** Derived, never stored: a {@code PREVIEWED} batch past its 24 h. */
    static final String EXPIRED = "EXPIRED";
    /** {@code importStatus} when a stored valid row no longer validates (rules changed since the upload). */
    static final String OUTDATED = "OUTDATED";

    public enum RowFilter { ALL, ERRORS, DUPLICATES }

    public record ImportResult(int householdsCreated, int guestsCreated, int tagsCreated, int rowsImported,
                               int rowsExcluded) {
    }

    public record BatchView(UUID id, String status, long version, int rowCount, int validCount, int errorCount,
                            int duplicateCount, Instant expiresAt, Instant createdAt, ImportResult result) {
    }

    public record DuplicateView(ImportPreview.On on, UUID matchedGuestId, Integer matchedRowNo, Name matchedGuestName) {
    }

    public record RowView(int rowNo, ImportPreview.Status status, Map<String, String> values,
                          List<ImportRowValidator.CellError> errors, List<DuplicateView> duplicates,
                          List<ImportPreview.Warning> warnings) {
    }

    private final WeddingAccess access;
    private final GuestImportSql sql;
    private final HouseholdRepository households;
    private final GuestRepository guests;
    private final TagRepository tags;
    private final RelationTypeRepository relationTypes;
    private final GuestRelationSql relationSql;
    private final IdempotentExecutor idempotency;
    private final ApplicationEventPublisher events;
    private final GuestAudit audit;
    private final JsonMapper json;
    private final Clock clock;
    private final RateLimiter limits;

    ImportService(WeddingAccess access, GuestImportSql sql, HouseholdRepository households, GuestRepository guests,
                  TagRepository tags, RelationTypeRepository relationTypes, GuestRelationSql relationSql,
                  IdempotentExecutor idempotency, ApplicationEventPublisher events,
                  GuestAudit audit, JsonMapper json, Clock clock, RateLimiter limits) {
        this.access = access;
        this.sql = sql;
        this.households = households;
        this.guests = guests;
        this.tags = tags;
        this.relationTypes = relationTypes;
        this.relationSql = relationSql;
        this.idempotency = idempotency;
        this.events = events;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.limits = limits;
    }

    /**
     * {@code createImport}: parse, validate, find duplicates, store the preview (24 h). A file within
     * the size limit takes a W3 token before the parse (API.md §A8: 20 an hour per user).
     */
    @RetryOnTransientDbError
    @Transactional
    public BatchView create(WeddingId wedding, byte[] file) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (file.length > ImportCsv.MAX_BYTES) {
            throw new DomainProblem(ProblemType.PAYLOAD_TOO_LARGE, "The file is larger than 1 MB.");
        }
        limits.consume(RateLimit.W3, ctx.userId().value().toString());
        List<ImportCsv.RawRow> rows = ImportCsv.parse(file);
        ImportPreview preview = ImportPreview.of(rows, sql.existingGuests(wedding.value()), sql.tagKeys(wedding.value()));
        ImportPreview.Counts counts = preview.counts();
        UUID id = Ids.newId();
        sql.insert(id, wedding.value(), sha256(file), counts.rows(), counts.valid(), counts.errors(),
                counts.duplicates(), json.writeValueAsString(preview), ctx.userId().value());
        return view(sql.find(wedding.value(), id).orElseThrow());
    }

    @Transactional(readOnly = true)
    public BatchView get(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        return view(sql.find(wedding.value(), id).orElseThrow(GuestProblems::notFound));
    }

    /** {@code listImportRows}: rows in {@code rowNo} order; 409 once the preview is gone or expired. */
    @Transactional(readOnly = true)
    public Page<RowView> rows(WeddingId wedding, UUID id, RowFilter filter, PageRequest page) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        BatchRow batch = sql.find(wedding.value(), id).orElseThrow(GuestProblems::notFound);
        Optional<String> stored = sql.preview(wedding.value(), id);
        if (stored.isEmpty() || batch.expired()) {
            throw notCommittable(batch);
        }
        ImportPreview preview = json.readValue(stored.get(), ImportPreview.class);
        Predicate<ImportPreview.Row> keep = switch (filter) {
            case ALL -> r -> true;
            case ERRORS -> r -> r.status() == ImportPreview.Status.ERROR;
            case DUPLICATES -> r -> !r.duplicates().isEmpty();
        };
        List<ImportPreview.Row> matching = preview.rows().stream().filter(keep).toList();
        List<ImportPreview.Row> slice = matching.stream().skip(page.offset()).limit(page.size()).toList();
        Set<UUID> matched = new HashSet<>();
        slice.forEach(r -> r.duplicates().forEach(d -> {
            if (d.matchedGuestId() != null) {
                matched.add(d.matchedGuestId());
            }
        }));
        Map<UUID, Name> names = sql.guestNames(wedding.value(), matched);
        List<RowView> items = slice.stream().map(r -> new RowView(r.rowNo(), r.status(), r.values(), r.errors(),
                r.duplicates().stream().map(d -> new DuplicateView(d.on(), d.matchedGuestId(), d.matchedRowNo(),
                        d.matchedGuestId() == null ? null : names.get(d.matchedGuestId()))).toList(),
                r.warnings())).toList();
        return new Page<>(items, page.page(), page.size(), matching.size());
    }

    /**
     * {@code commitImport} (D-33). A replay with the same key returns the stored response; a
     * batch that is already {@code COMMITTED} returns its stored result under any key.
     */
    @RetryOnTransientDbError
    @Transactional
    public ImportResult commit(WeddingId wedding, UUID id, IdempotencyKey key, long version,
                               List<Integer> excludedRows) {
        Set<Integer> excluded = excluded(excludedRows);
        sql.commitStatementTimeout();
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        String canonical = "importId=" + id + "\nversion=" + version + "\nexcludedRows=" + excluded;
        return idempotency.execute(wedding, key, "POST " + COMMIT_ROUTE,
                        RequestFingerprint.of("POST", COMMIT_ROUTE, canonical), ImportResult.class,
                        () -> new StoredResponse<>(200, doCommit(ctx, id, version, excluded)))
                .response().body();
    }

    /** {@code cancelImport}: {@code CANCELLED} and the preview nulled; idempotent; 409 once committed. */
    @RetryOnTransientDbError
    @Transactional
    public void cancel(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        BatchRow batch = sql.lock(wedding.value(), id).orElseThrow(GuestProblems::notFound);
        switch (batch.status()) {
            case "COMMITTED" -> throw notCommittable(batch);
            case "CANCELLED" -> {
            }
            default -> sql.markCancelled(wedding.value(), id);
        }
    }

    /** The hourly purge of uncommitted previews past their 24 h (LLD §4.5). */
    @Transactional
    public int purgeExpired() {
        return sql.purgeExpired();
    }

    private ImportResult doCommit(WeddingContext ctx, UUID id, long version, Set<Integer> excluded) {
        UUID wedding = ctx.weddingId().value();
        BatchRow batch = sql.lock(wedding, id).orElseThrow(GuestProblems::notFound);           // L0 batch
        if (batch.status().equals("COMMITTED")) {
            return json.readValue(batch.result(), ImportResult.class);
        }
        if (!batch.status().equals("PREVIEWED") || batch.expired()) {
            throw notCommittable(batch);
        }
        GuestProblems.requireVersion(version, batch.version());
        ImportPreview preview = json.readValue(sql.preview(wedding, id).orElseThrow(), ImportPreview.class);
        ImportPlan plan;
        try {
            plan = ImportPlan.of(preview, excluded);
        } catch (ImportPlan.Outdated e) {
            throw notCommittable(OUTDATED);
        }
        Instant now = clock.instant();

        Map<String, UUID> tagIds = new HashMap<>();
        int tagsCreated = 0;
        if (!plan.tagNames().isEmpty()) {
            access.requireUnderWeddingLock(ctx.weddingId(), WeddingRole.EDITOR, AccessIntent.WRITE);   // L1
            sql.keyShareTagsByName(wedding, plan.tagNames())
                    .forEach((name, tagId) -> tagIds.put(ImportRowValidator.tagKey(name), tagId));
            List<Tag> created = new ArrayList<>();
            for (String name : plan.tagNames()) {
                if (!tagIds.containsKey(ImportRowValidator.tagKey(name))) {
                    UUID tagId = Ids.newId();
                    created.add(Tag.create(tagId, wedding, name, now));
                    tagIds.put(ImportRowValidator.tagKey(name), tagId);
                }
            }
            if (!created.isEmpty() && sql.countTags(wedding) + created.size() > Tag.MAX_PER_WEDDING) {
                throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                        "A wedding can have at most " + Tag.MAX_PER_WEDDING + " tags.");
            }
            tags.saveAll(created);
            tags.flush();
            tagsCreated = created.size();
        }

        Map<String, UUID> typeIds = relationTypes(ctx, plan.relationTypeNames(), !plan.tagNames().isEmpty(), now);

        List<Household> newHouseholds = new ArrayList<>();
        List<Guest> newGuests = new ArrayList<>();
        List<UUID> linkGuests = new ArrayList<>();
        List<UUID> linkTags = new ArrayList<>();
        for (PlannedHousehold planned : plan.households()) {
            UUID householdId = Ids.newId();
            newHouseholds.add(Household.create(householdId, wedding, planned.fields(), now));
            for (ImportedGuest g : planned.guests()) {
                UUID guestId = Ids.newId();
                Guest guest = Guest.create(guestId, wedding, householdId, g.guest(), GuestOrigin.IMPORT, now);
                guest.updateRelations(new GuestRelations(g.side(), g.relation(), g.relationTypeName() == null ? null
                        : typeIds.get(ImportRowValidator.tagKey(g.relationTypeName())), g.closeness()), now);
                newGuests.add(guest);
                for (String tag : g.tags()) {
                    linkGuests.add(guestId);
                    linkTags.add(tagIds.get(ImportRowValidator.tagKey(tag)));
                }
            }
        }
        households.saveAll(newHouseholds);
        households.flush();
        for (Household h : newHouseholds) {
            events.publishEvent(new HouseholdCreated(ctx.weddingId(), HouseholdId.of(h.id()), now));
        }
        guests.saveAll(newGuests);
        guests.flush();
        sql.linkTags(wedding, linkGuests, linkTags);

        ImportResult result = new ImportResult(newHouseholds.size(), newGuests.size(), tagsCreated,
                plan.rowsImported(), batch.rowCount() - plan.rowsImported());
        sql.markCommitted(wedding, id, json.writeValueAsString(result));
        audit.record(ctx.weddingId(), ctx.userId(), AuditAction.IMPORT_COMMITTED, IMPORT_BATCH, id, Map.of(),
                Map.of("households", result.householdsCreated(), "guests", result.guestsCreated(),
                        "tags", result.tagsCreated(), "rowsImported", result.rowsImported(),
                        "rowsExcluded", result.rowsExcluded()));
        return result;
    }

    /**
     * D-116: the relation types the rows name, by lower-cased name: existing ones held
     * {@code FOR KEY SHARE}, missing ones created with the category {@code OTHER} (the couple can
     * change it), counted against the cap under L1 like tags (taken here unless the tags took it).
     */
    private Map<String, UUID> relationTypes(WeddingContext ctx, Set<String> names, boolean underL1, Instant now) {
        Map<String, UUID> ids = new HashMap<>();
        if (names.isEmpty()) {
            return ids;
        }
        UUID wedding = ctx.weddingId().value();
        if (!underL1) {
            access.requireUnderWeddingLock(ctx.weddingId(), WeddingRole.EDITOR, AccessIntent.WRITE);   // L1
        }
        ids.putAll(relationSql.keyShareRelationTypesByName(wedding, names));
        List<RelationType> created = new ArrayList<>();
        for (String name : names) {
            String key = ImportRowValidator.tagKey(name);
            if (!ids.containsKey(key)) {
                UUID typeId = Ids.newId();
                created.add(RelationType.create(typeId, wedding, name, RelationCategory.OTHER, now));
                ids.put(key, typeId);
            }
        }
        if (!created.isEmpty()
                && relationTypes.countInWedding(wedding) + created.size() > RelationType.MAX_PER_WEDDING) {
            throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                    "A wedding can have at most " + RelationType.MAX_PER_WEDDING + " relation types.");
        }
        relationTypes.saveAll(created);
        relationTypes.flush();
        return ids;
    }

    /** {@code excludedRows}: row numbers 1–2,000; duplicates are ignored. Sorted for the fingerprint. */
    private static Set<Integer> excluded(List<Integer> rows) {
        if (rows == null) {
            return new TreeSet<>();
        }
        FieldErrors errors = new FieldErrors();
        if (rows.size() > ImportCsv.MAX_ROWS) {
            errors.add("/excludedRows", FieldErrorCode.TOO_MANY_ITEMS);
            errors.throwIfAny();
        }
        Set<Integer> out = new TreeSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Integer row = rows.get(i);
            if (row == null || row < 1 || row > ImportCsv.MAX_ROWS) {
                errors.add("/excludedRows/" + i, FieldErrorCode.OUT_OF_RANGE);
            } else {
                out.add(row);
            }
        }
        errors.throwIfAny();
        return out;
    }

    private BatchView view(BatchRow b) {
        ImportResult result = b.result() == null ? null : json.readValue(b.result(), ImportResult.class);
        return new BatchView(b.id(), status(b), b.version(), b.rowCount(), b.validCount(), b.errorCount(),
                b.duplicateCount(), b.expiresAt(), b.createdAt(), result);
    }

    /**
     * 409 {@code import-not-committable} (PROBLEM_TYPES §2): {@code importStatus} is the batch's
     * status as {@link #status} reports it ({@code CANCELLED}, {@code COMMITTED}, {@code EXPIRED}).
     */
    private static DomainProblem notCommittable(BatchRow batch) {
        return notCommittable(status(batch));
    }

    private static DomainProblem notCommittable(String importStatus) {
        return new DomainProblem(ProblemType.IMPORT_NOT_COMMITTABLE, "This import can no longer be used.",
                Map.of("importStatus", importStatus));
    }

    /** {@code EXPIRED}: a {@code PREVIEWED} batch past {@code expires_at} that the hourly purge hasn't deleted yet. */
    static String status(BatchRow batch) {
        return batch.status().equals("PREVIEWED") && batch.expired() ? EXPIRED : batch.status();
    }

    private static byte[] sha256(byte[] file) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(file);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
