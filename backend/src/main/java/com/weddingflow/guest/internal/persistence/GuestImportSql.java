package com.weddingflow.guest.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.guest.internal.importing.ImportPreview.ExistingGuest;

/**
 * The CSV import's statements on {@code guest.import_batch} (LLD §5.5, §6.2), plus the reads it
 * needs for duplicate detection and tags. Constant SQL with bind parameters only (TENANCY §3.5),
 * every statement scoped by {@code wedding_id} (US-02). The preview and the result are JSON text
 * written and read by the service; the batch's expiry is decided by the database clock, like the
 * purge function's.
 */
@Repository
public class GuestImportSql {

    private final JdbcClient jdbc;

    GuestImportSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record BatchRow(UUID id, String status, long version, int rowCount, int validCount, int errorCount,
                           int duplicateCount, Instant expiresAt, Instant createdAt, String result, boolean expired) {
    }

    public record Name(String firstName, String lastName) {
    }

    private static final String BATCH_COLUMNS = """
            id, status, version, row_count, valid_count, error_count, duplicate_count, expires_at, created_at,
            result::text AS result, expires_at <= now() AS expired
            """;

    /** CONCURRENCY §9: a long commit is cut off instead of holding its locks indefinitely. */
    public void commitStatementTimeout() {
        jdbc.sql("SET LOCAL statement_timeout = '60s'").update();
    }

    public void insert(UUID id, UUID wedding, byte[] fileSha256, int rowCount, int validCount, int errorCount,
                       int duplicateCount, String previewJson, UUID createdBy) {
        jdbc.sql("""
                INSERT INTO guest.import_batch
                       (id, wedding_id, status, file_sha256, row_count, valid_count, error_count, duplicate_count,
                        preview, created_by_user_id, expires_at, created_at)
                VALUES (:id, :wedding, 'PREVIEWED', :sha, :rows, :valid, :errors, :duplicates,
                        CAST(:preview AS jsonb), :user, now() + interval '24 hours', now())
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("sha", fileSha256)
                .param("rows", rowCount)
                .param("valid", validCount)
                .param("errors", errorCount)
                .param("duplicates", duplicateCount)
                .param("preview", previewJson)
                .param("user", createdBy)
                .update();
    }

    public Optional<BatchRow> find(UUID wedding, UUID id) {
        return jdbc.sql("SELECT " + BATCH_COLUMNS + " FROM guest.import_batch WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding)
                .param("id", id)
                .query(GuestImportSql::batch)
                .optional();
    }

    /** L0 batch lock (CONCURRENCY §9): {@code FOR UPDATE}, so two commits or a commit and a cancel serialize. */
    public Optional<BatchRow> lock(UUID wedding, UUID id) {
        return jdbc.sql("SELECT " + BATCH_COLUMNS
                        + " FROM guest.import_batch WHERE wedding_id = :wedding AND id = :id FOR UPDATE")
                .param("wedding", wedding)
                .param("id", id)
                .query(GuestImportSql::batch)
                .optional();
    }

    /** The stored preview as JSON text; empty once committed or cancelled (nulled). */
    public Optional<String> preview(UUID wedding, UUID id) {
        return jdbc.sql("SELECT preview::text FROM guest.import_batch WHERE wedding_id = :wedding AND id = :id")
                .param("wedding", wedding)
                .param("id", id)
                .query((rs, n) -> Optional.ofNullable(rs.getString(1)))
                .optional()
                .flatMap(p -> p);
    }

    public void markCommitted(UUID wedding, UUID id, String resultJson) {
        jdbc.sql("""
                UPDATE guest.import_batch
                   SET status = 'COMMITTED', preview = NULL, result = CAST(:result AS jsonb), committed_at = now(),
                       version = version + 1
                 WHERE wedding_id = :wedding AND id = :id AND status = 'PREVIEWED'
                """)
                .param("result", resultJson)
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    public void markCancelled(UUID wedding, UUID id) {
        jdbc.sql("""
                UPDATE guest.import_batch SET status = 'CANCELLED', preview = NULL, version = version + 1
                 WHERE wedding_id = :wedding AND id = :id AND status = 'PREVIEWED'
                """)
                .param("wedding", wedding)
                .param("id", id)
                .update();
    }

    /** The GST-6 keys of the wedding's guests, ascending id: one read per upload (LLD §6.2). */
    public List<ExistingGuest> existingGuests(UUID wedding) {
        return jdbc.sql("""
                SELECT id, name_key, email_key, phone_key FROM guest.guest
                 WHERE wedding_id = :wedding AND anonymized_at IS NULL ORDER BY id
                """)
                .param("wedding", wedding)
                .query((rs, n) -> new ExistingGuest(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4)))
                .list();
    }

    /** The wedding's tag names, lower-cased by the database like {@code uq_tag_name}. */
    public Set<String> tagKeys(UUID wedding) {
        return new HashSet<>(jdbc.sql("SELECT lower(name) FROM guest.tag WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(String.class)
                .list());
    }

    public int countTags(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM guest.tag WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(Integer.class)
                .single();
    }

    /**
     * The existing tags among {@code names} (matched case-insensitively), name as given → id,
     * {@code FOR KEY SHARE} in ascending id so none is deleted before the links are inserted.
     */
    public Map<String, UUID> keyShareTagsByName(UUID wedding, Collection<String> names) {
        Map<String, UUID> out = new HashMap<>();
        if (names.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT n.name, t.id
                  FROM guest.tag t
                  JOIN unnest(CAST(:names AS text[])) AS n(name) ON lower(t.name) = lower(n.name)
                 WHERE t.wedding_id = :wedding
                 ORDER BY t.id FOR KEY SHARE OF t
                """)
                .param("wedding", wedding)
                .param("names", names.toArray(String[]::new))
                .query((ResultSet rs) -> {
                    while (rs.next()) {
                        out.put(rs.getString(1), rs.getObject(2, UUID.class));
                    }
                    return null;
                });
        return out;
    }

    /** One link per {@code (guests[i], tags[i])} pair; the guests are new, so nothing can conflict. */
    public void linkTags(UUID wedding, List<UUID> guests, List<UUID> tags) {
        if (guests.isEmpty()) {
            return;
        }
        jdbc.sql("""
                INSERT INTO guest.guest_tag (wedding_id, guest_id, tag_id)
                SELECT :wedding, x.guest_id, x.tag_id FROM unnest(:guests, :tags) AS x(guest_id, tag_id)
                """)
                .param("wedding", wedding)
                .param("guests", guests.toArray(UUID[]::new))
                .param("tags", tags.toArray(UUID[]::new))
                .update();
    }

    /** G-8: current names of matched guests; deleted ones are absent. */
    public Map<UUID, Name> guestNames(UUID wedding, Collection<UUID> guests) {
        Map<UUID, Name> out = new HashMap<>();
        if (guests.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT id, first_name, last_name FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids)")
                .param("wedding", wedding)
                .param("ids", guests.stream().sorted().toArray(UUID[]::new))
                .query((ResultSet rs) -> {
                    while (rs.next()) {
                        out.put(rs.getObject(1, UUID.class), new Name(rs.getString(2), rs.getString(3)));
                    }
                    return null;
                });
        return out;
    }

    /** The hourly purge of expired previews (definer function, TENANCY §4.3). */
    public int purgeExpired() {
        return jdbc.sql("SELECT guest.purge_expired_import_batches()").query(Integer.class).single();
    }

    private static BatchRow batch(ResultSet rs, int n) throws SQLException {
        return new BatchRow(rs.getObject("id", UUID.class), rs.getString("status"), rs.getLong("version"),
                rs.getInt("row_count"), rs.getInt("valid_count"), rs.getInt("error_count"),
                rs.getInt("duplicate_count"), rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("result"),
                rs.getBoolean("expired"));
    }
}
