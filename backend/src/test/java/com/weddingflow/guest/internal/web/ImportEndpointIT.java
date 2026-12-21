package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.internal.app.ImportService;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * CSV import over HTTP (API.md §B5; GST-5, GST-6, US-03, D-33; LLD §5.5, §6.2; CONCURRENCY §9):
 * file checks, row validation and duplicate warnings in the preview, the all-or-nothing commit
 * with its invitations and audit entry, the {@code Idempotency-Key} protocol, the batch states and
 * two commits racing for one batch.
 */
class ImportEndpointIT extends AbstractPostgresIT {

    private static final String HEADER = "household,first_name,last_name,age_group,needs_seat,email,phone,tags,"
            + "household_email,household_phone,plus_one_allowance,notes\n";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ImportService imports;

    WeddingApi api;
    User owner;
    User editor;
    UUID wedding;
    String path;
    ExecutorService pool;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    // ---- preview ----------------------------------------------------------------------------------

    @Test
    void previewValidatesRowsAndFindsDuplicatesWithoutCreatingAnything() throws Exception {
        UUID existing = existingGuest("Dana", "Levi");
        String csv = "\uFEFF" + HEADER
                + "The Levis,Dana,Levi,,,,,Family;family,levis@example.test,'+972501234567,2,\n"   // dup NAME (db)
                + "The Levis,Tom,Levi,INFANT,false,,,,,,,\n"
                + "The Cohens,Noa,,ADULT,false,not-an-email,12345,,,,11,\n"                        // 4 errors
                + "The Cohens,,Cohen,ALIEN,maybe,,,,,,x,\n"                                       // 4 errors
                + "The Cohens,Dana,Levi,,,,,,,,,\n"                                               // dup NAME db + row 1
                + ",,,,,,,,,,,\n";                                                                // blank: skipped
        Response created = api.upload(editor, path + "/imports", csv.getBytes(StandardCharsets.UTF_8));

        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(created.raw().getHeader("Location")).endsWith(path + "/imports/" + created.id());
        assertThat(created.text("status")).isEqualTo("PREVIEWED");
        assertThat(created.body().get("rowCount").asInt()).isEqualTo(5);
        assertThat(created.body().get("validCount").asInt()).isEqualTo(3);
        assertThat(created.body().get("errorCount").asInt()).isEqualTo(2);
        assertThat(created.body().get("duplicateCount").asInt()).isEqualTo(2);
        assertThat(created.body().get("result").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isEqualTo(1);

        JsonNode all = api.get(editor, path + "/imports/" + created.id() + "/rows").body();
        assertThat(all.has("totalItems")).as(all.toString()).isTrue();
        assertThat(all.get("totalItems").asInt()).isEqualTo(5);
        JsonNode first = all.get("items").get(0);
        assertThat(first.get("status").asString()).isEqualTo("VALID");
        assertThat(first.get("values").get("household_phone").asString()).isEqualTo("+972501234567");
        assertThat(first.get("values").get("notes").isNull()).isTrue();
        JsonNode dup = first.get("duplicates").get(0);
        assertThat(dup.get("on").asString()).isEqualTo("NAME");
        assertThat(dup.get("matchedGuestId").asString()).isEqualTo(existing.toString());
        assertThat(dup.get("matchedGuestName").get("firstName").asString()).isEqualTo("Dana");
        assertThat(all.get("items").get(1).get("duplicates")).isEmpty();
        assertThat(first.get("warnings")).isEmpty();

        assertThat(errors(all.get("items").get(2))).containsExactlyInAnyOrder("email:INVALID_EMAIL",
                "phone:INVALID_PHONE", "plus_one_allowance:OUT_OF_RANGE", "needs_seat:NEEDS_SEAT_REQUIRED");
        assertThat(errors(all.get("items").get(3))).containsExactlyInAnyOrder("first_name:REQUIRED",
                "age_group:UNKNOWN_VALUE", "needs_seat:INVALID_FORMAT", "plus_one_allowance:INVALID_FORMAT");

        JsonNode errorsOnly = api.get(editor, path + "/imports/" + created.id() + "/rows?filter=ERRORS").body();
        assertThat(errorsOnly.get("totalItems").asInt()).isEqualTo(2);
        JsonNode duplicates = api.get(editor, path + "/imports/" + created.id() + "/rows?filter=DUPLICATES&size=1")
                .body();
        assertThat(duplicates.get("totalItems").asInt()).isEqualTo(2);
        assertThat(duplicates.get("items")).hasSize(1);
        JsonNode second = api.get(editor, path + "/imports/" + created.id() + "/rows?filter=DUPLICATES&page=1&size=1")
                .body().get("items").get(0);
        assertThat(second.get("rowNo").asInt()).isEqualTo(5);
        assertThat(second.get("duplicates").get(0).get("on").asString()).isEqualTo("NAME");
        assertThat(second.get("duplicates").get(0).get("matchedGuestId").asString()).isEqualTo(existing.toString());
        assertThat(second.get("duplicates").get(1).get("on").asString()).isEqualTo("NAME");
        assertThat(second.get("duplicates").get(1).get("matchedRowNo").asInt()).isEqualTo(1);
        assertThat(second.get("duplicates").get(1).get("matchedGuestName").isNull()).isTrue();

        assertThat(api.get(editor, path + "/imports/" + created.id()).body().get("validCount").asInt())
                .isEqualTo(3);
    }

    /** D-74: a later row's conflicting household value is reported with the value kept. */
    @Test
    void conflictingHouseholdValuesAreWarnings() throws Exception {
        UUID batch = upload("The Levis,Dana,,,,,,,levis@example.test,,1,\nThe Levis,Tom,,,,,,,tom@example.test,,1,\n",
                HEADER);
        JsonNode rows = api.get(editor, path + "/imports/" + batch + "/rows").body().get("items");
        assertThat(rows.get(0).get("warnings")).isEmpty();
        JsonNode warning = rows.get(1).get("warnings").get(0);
        assertThat(warning.get("column").asString()).isEqualTo("household_email");
        assertThat(warning.get("code").asString()).isEqualTo("HOUSEHOLD_VALUE_CONFLICT");
        assertThat(warning.get("keptValue").asString()).isEqualTo("levis@example.test");
        assertThat(warning.get("keptRowNo").asInt()).isEqualTo(1);
        assertThat(rows.get(1).get("status").asString()).isEqualTo("VALID");

        assertThat(commit(editor, batch, 0, List.of(), "warn").status()).isEqualTo(200);
        assertThat(rows("SELECT contact_email FROM guest.household WHERE wedding_id = ?", wedding))
                .containsExactly(Map.of("contact_email", "levis@example.test"));
    }

    /** A control character other than NUL is a cell error, not a file error (#39 review). */
    @Test
    void aControlCharacterInACellIsARowError() throws Exception {
        UUID batch = upload("The Levis,Dana,,,,,,,,,,bad\u0001note\n", HEADER);
        JsonNode row = api.get(editor, path + "/imports/" + batch + "/rows").body().get("items").get(0);
        assertThat(row.get("status").asString()).isEqualTo("ERROR");
        assertThat(errors(row)).containsExactly("notes:INVALID_CHARACTERS");
    }

    @Test
    void fileLevelProblemsAreRejected() throws Exception {
        assertFileProblem(new byte[] {'h', 'o', 'u', (byte) 0xC3, (byte) 0x28, '\n'}, "CSV_ENCODING");
        assertFileProblem(bytes("household,first_name,shoe_size\nA,B,42\n"), "CSV_HEADER");
        assertFileProblem(bytes("household,last_name\nA,B\n"), "CSV_HEADER");
        assertFileProblem(bytes("household,first_name,First_Name\nA,B,C\n"), "CSV_HEADER");
        assertFileProblem(bytes(""), "CSV_HEADER");
        StringBuilder many = new StringBuilder("household,first_name\n");
        for (int i = 0; i < 2001; i++) {
            many.append("H").append(i).append(",G\n");
        }
        assertFileProblem(bytes(many.toString()), "CSV_TOO_MANY_ROWS");

        Response unclosed = api.upload(editor, path + "/imports", bytes("household,first_name\n\"A,B\n"));
        assertThat(unclosed.status()).isEqualTo(400);
        assertThat(unclosed.fieldErrors()).containsExactly(Map.entry("/file", "MALFORMED_BODY"));
        // FastCSV's default limit: at most 16,384 fields per row.
        Response tooManyFields = api.upload(editor, path + "/imports",
                bytes("household,first_name\nA,B" + ",x".repeat(16_383) + "\n"));
        assertThat(tooManyFields.status()).isEqualTo(400);
        assertThat(tooManyFields.fieldErrors()).containsExactly(Map.entry("/file", "MALFORMED_BODY"));

        // NUL is valid UTF-8 but can't be stored (jsonb): refused for the whole file, wherever it is.
        assertFileProblem(bytes("household,first_name,notes\nH,G,a\u0000b\n"), "CSV_ENCODING");
        assertFileProblem(bytes("household,first_name\nH\u0000,G\n"), "CSV_ENCODING");
        assertFileProblem(bytes("household,first_name,rsvp_status\nH,G,x\u0000\n"), "CSV_ENCODING");

        ByteArrayOutputStream big = new ByteArrayOutputStream();
        big.writeBytes(bytes("household,first_name,notes\n"));
        while (big.size() <= 1024 * 1024) {
            big.writeBytes(bytes("H,G," + "x".repeat(1000) + "\n"));
        }
        Response tooLarge = api.upload(editor, path + "/imports", big.toByteArray());
        assertThat(tooLarge.status()).isEqualTo(413);
        assertThat(tooLarge.problem()).isEqualTo("payload-too-large");

        assertThat(count("SELECT count(*) FROM guest.import_batch WHERE wedding_id = ?", wedding)).isZero();
    }

    /** The export's header (with its read-only columns) and its formula guard import back as they were. */
    @Test
    void anExportImportsBack() throws Exception {
        UUID household = api.postJson(owner, path + "/households", Map.of("displayName", "=Levis",
                "contactPhone", "+972501234567", "guests", List.of(Map.of("firstName", "-Dana", "lastName", "Levi"),
                        Map.of("firstName", "Tom", "ageGroup", "INFANT", "needsSeat", false)))).id();
        byte[] export = api.get(owner, path + "/exports/guests.csv").raw().getContentAsByteArray();
        api.delete(owner, path + "/households/" + household);

        Response created = api.upload(owner, path + "/imports", export);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(created.body().get("validCount").asInt()).isEqualTo(2);
        Response committed = commit(owner, created.id(), 0, List.of(), "round-trip");
        assertThat(committed.status()).as(String.valueOf(committed.body())).isEqualTo(200);

        assertThat(rows("SELECT display_name, contact_phone FROM guest.household WHERE wedding_id = ?", wedding))
                .containsExactly(Map.of("display_name", "=Levis", "contact_phone", "+972501234567"));
        assertThat(rows("SELECT first_name, age_group, needs_seat::text AS seat, origin FROM guest.guest "
                + "WHERE wedding_id = ? ORDER BY first_name", wedding)).containsExactly(
                Map.of("first_name", "-Dana", "age_group", "ADULT", "seat", "true", "origin", "IMPORT"),
                Map.of("first_name", "Tom", "age_group", "INFANT", "seat", "false", "origin", "IMPORT"));
    }

    // ---- commit -----------------------------------------------------------------------------------

    /**
     * D-112: a row without a household value is a solo guest: a household of its own named after
     * the guest, its contact email and phone falling back to the guest's. A file may leave the
     * household column out altogether.
     */
    @Test
    void rowsWithoutAHouseholdBecomeSoloGuests() throws Exception {
        String csv = HEADER
                + ",Dana,Levi,,,dana@example.test,'+972521234567,,,,1,\n"
                + "The Cohens,Noa,Cohen,,,,,,,,,\n"
                + ",Ron,,,,,,,ron.home@example.test,,,\n"
                + "The Cohens,Avi,Cohen,,,,,,,,,\n"
                + ",Dana,Levi,,,,,,,,,\n";
        Response created = api.upload(editor, path + "/imports", bytes(csv));
        assertThat(created.body().get("validCount").asInt()).as(String.valueOf(created.body())).isEqualTo(5);

        Response committed = commit(editor, created.id(), 0, List.of(), "solo-1");

        assertThat(committed.status()).as(String.valueOf(committed.body())).isEqualTo(200);
        assertThat(committed.body().get("householdsCreated").asInt()).isEqualTo(4);
        assertThat(rows("""
                SELECT h.display_name, h.contact_email, h.contact_phone, h.plus_one_allowance::text AS a,
                       (SELECT count(*) FROM guest.guest g WHERE g.household_id = h.id)::text AS members
                  FROM guest.household h WHERE h.wedding_id = ? ORDER BY h.display_name, h.contact_email""", wedding))
                .containsExactly(
                        Map.of("display_name", "Dana Levi", "contact_email", "dana@example.test",
                                "contact_phone", "+972521234567", "a", "1", "members", "1"),
                        row("display_name", "Dana Levi", "contact_email", null, "contact_phone", null, "a", "0",
                                "members", "1"),
                        row("display_name", "Ron", "contact_email", "ron.home@example.test", "contact_phone", null,
                                "a", "0", "members", "1"),
                        row("display_name", "The Cohens", "contact_email", null, "contact_phone", null, "a", "0",
                                "members", "2"));
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(4);

        Response noColumn = api.upload(editor, path + "/imports",
                bytes("first_name,last_name,email\nMaya,Golan,maya@example.test\n"));
        assertThat(noColumn.status()).as(String.valueOf(noColumn.body())).isEqualTo(201);
        assertThat(commit(editor, noColumn.id(), 0, List.of(), "solo-2").status()).isEqualTo(200);
        assertThat(rows("SELECT contact_email FROM guest.household WHERE wedding_id = ? AND display_name = 'Maya Golan'",
                wedding)).containsExactly(Map.of("contact_email", "maya@example.test"));
    }

    @Test
    void commitCreatesHouseholdsGuestsTagsAndInvitationsInOneTransaction() throws Exception {
        api.postJson(owner, path + "/tags", Map.of("name", "Family"));
        String csv = HEADER
                + "The Levis,Dana,Levi,,,dana@example.test,,family;Friends,,,1,\n"
                + "The Levis,Tom,Levi,CHILD,,,,friends,levis@example.test,+972501234567,2,likes trains\n"
                + "The Cohens,Noa,Cohen,,,,,,,,,\n"
                + "The Mizrahis,Avi,,,,,,Work,,,,\n"
                + "Bad,,,,,,,,,,,\n";
        Response created = api.upload(editor, path + "/imports", bytes(csv));

        Response committed = commit(editor, created.id(), 0, List.of(4), "commit-1");

        assertThat(committed.status()).as(String.valueOf(committed.body())).isEqualTo(200);
        assertThat(committed.body().get("householdsCreated").asInt()).isEqualTo(2);
        assertThat(committed.body().get("guestsCreated").asInt()).isEqualTo(3);
        assertThat(committed.body().get("tagsCreated").asInt()).isEqualTo(1);
        assertThat(committed.body().get("rowsImported").asInt()).isEqualTo(3);
        assertThat(committed.body().get("rowsExcluded").asInt()).isEqualTo(2);

        assertThat(rows("SELECT display_name, contact_email, contact_phone, plus_one_allowance::text AS a "
                + "FROM guest.household WHERE wedding_id = ? ORDER BY display_name", wedding)).containsExactly(
                row("display_name", "The Cohens", "contact_email", null, "contact_phone", null, "a", "0"),
                Map.of("display_name", "The Levis", "contact_email", "levis@example.test",
                        "contact_phone", "+972501234567", "a", "1"));
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ? AND origin = 'IMPORT'", wedding))
                .isEqualTo(3);
        assertThat(created.body().get("validCount").asInt()).isEqualTo(4);
        assertThat(rows("SELECT t.name FROM guest.tag t WHERE t.wedding_id = ? ORDER BY t.name", wedding))
                .extracting(r -> r.get("name")).containsExactly("Family", "Friends");
        assertThat(rows("""
                SELECT g.first_name || ':' || t.name AS link FROM guest.guest_tag gt
                  JOIN guest.guest g ON g.id = gt.guest_id JOIN guest.tag t ON t.id = gt.tag_id
                 WHERE gt.wedding_id = ? ORDER BY 1""", wedding)).extracting(r -> r.get("link"))
                .containsExactly("Dana:Family", "Dana:Friends", "Tom:Friends");
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(rows("SELECT status, (preview IS NULL)::text AS nulled, version::text AS v "
                + "FROM guest.import_batch WHERE id = ?", created.id()))
                .containsExactly(Map.of("status", "COMMITTED", "nulled", "true", "v", "1"));
        assertThat(auditActions(wedding)).contains("IMPORT_COMMITTED");
        assertThat(rows("SELECT target_type, details->'counts'->>'guests' AS guests FROM audit.audit_entry "
                + "WHERE wedding_id = ? AND action = 'IMPORT_COMMITTED'", wedding))
                .containsExactly(Map.of("target_type", "IMPORT_BATCH", "guests", "3"));

        Response batch = api.get(editor, path + "/imports/" + created.id());
        assertThat(batch.text("status")).isEqualTo("COMMITTED");
        assertThat(batch.body().get("result").get("guestsCreated").asInt()).isEqualTo(3);
        Response rowsAfter = api.get(editor, path + "/imports/" + created.id() + "/rows");
        assertThat(rowsAfter.status()).isEqualTo(409);
        assertThat(rowsAfter.problem()).isEqualTo("import-not-committable");
    }

    @Test
    void theIdempotencyKeyIsRequiredAndReplaysTheFirstResponse() throws Exception {
        UUID batch = upload("The Levis,Dana\nThe Cohens,Noa\n");

        Response missing = api.postJson(editor, path + "/imports/" + batch + "/commit", Map.of("version", 0));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(missing.fieldErrors()).containsExactly(Map.entry("#/header/Idempotency-Key",
                "IDEMPOTENCY_KEY_REQUIRED"));
        Response malformed = commit(editor, batch, 0, List.of(), "not a key!");
        assertThat(malformed.fieldErrors()).containsExactly(Map.entry("#/header/Idempotency-Key", "INVALID_FORMAT"));

        Response first = commit(editor, batch, 0, List.of(), "key-1");
        Response replay = commit(editor, batch, 0, List.of(), "key-1");
        assertThat(first.status()).isEqualTo(200);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());

        Response reused = commit(editor, batch, 0, List.of(2), "key-1");
        assertThat(reused.status()).isEqualTo(422);
        assertThat(reused.problem()).isEqualTo("idempotency-key-reused");
        Response otherUser = commit(owner, batch, 0, List.of(), "key-1");
        assertThat(otherUser.status()).isEqualTo(422);

        // A committed batch returns its result under any new key, whatever the version.
        Response again = commit(owner, batch, 0, List.of(), "key-2");
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body()).isEqualTo(first.body());
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE wedding_id = ?", wedding))
                .isEqualTo(2);
        assertThat(auditActions(wedding).stream().filter("IMPORT_COMMITTED"::equals)).hasSize(1);
    }

    @Test
    void batchStatesDecideWhatIsAllowed() throws Exception {
        UUID stale = upload("The Levis,Dana\n");
        Response staleVersion = commit(editor, stale, 3, List.of(), "stale");
        assertThat(staleVersion.status()).isEqualTo(409);
        assertThat(staleVersion.problem()).isEqualTo("stale-version");
        Response outOfRange = commit(editor, stale, 0, List.of(0, 2001), "range");
        assertThat(outOfRange.fieldErrors()).containsExactly(Map.entry("/excludedRows/0", "OUT_OF_RANGE"),
                Map.entry("/excludedRows/1", "OUT_OF_RANGE"));

        UUID cancelled = upload("The Levis,Dana\n");
        assertThat(api.delete(editor, path + "/imports/" + cancelled).status()).isEqualTo(204);
        assertThat(api.delete(editor, path + "/imports/" + cancelled).status()).isEqualTo(204);
        assertThat(rows("SELECT status, (preview IS NULL)::text AS nulled FROM guest.import_batch WHERE id = ?",
                cancelled)).containsExactly(Map.of("status", "CANCELLED", "nulled", "true"));
        Response commitCancelled = commit(editor, cancelled, 1, List.of(), "cancelled");
        assertThat(commitCancelled.status()).isEqualTo(409);
        assertThat(commitCancelled.problem()).isEqualTo("import-not-committable");
        assertThat(commitCancelled.text("importStatus")).isEqualTo("CANCELLED");

        UUID expired = upload("The Levis,Dana\n");
        expire(expired);
        assertThat(api.get(editor, path + "/imports/" + expired).text("status")).isEqualTo("EXPIRED");
        Response commitExpired = commit(editor, expired, 0, List.of(), "expired");
        assertThat(commitExpired.status()).isEqualTo(409);
        assertThat(commitExpired.text("importStatus")).isEqualTo("EXPIRED");
        assertThat(api.get(editor, path + "/imports/" + expired + "/rows").status()).isEqualTo(409);

        UUID committed = upload("The Levis,Dana\n");
        assertThat(commit(editor, committed, 0, List.of(), "ok").status()).isEqualTo(200);
        Response cancelCommitted = api.delete(editor, path + "/imports/" + committed);
        assertThat(cancelCommitted.status()).isEqualTo(409);
        assertThat(cancelCommitted.problem()).isEqualTo("import-not-committable");

        assertThat(api.get(editor, path + "/imports/" + UUID.randomUUID()).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE wedding_id = ?", wedding))
                .isEqualTo(1);

        assertThat(imports.purgeExpired()).isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.import_batch WHERE id = ?", expired)).isZero();
        assertThat(count("SELECT count(*) FROM guest.import_batch WHERE id = ?", cancelled)).isEqualTo(1);
    }

    /** A member of wedding B can't reach wedding A's import through B's path (US-02): 404, no key row. */
    @Test
    void anotherWeddingsImportIsNotFound() throws Exception {
        UUID batch = upload("The Levis,Dana\n");
        User other = api.signIn("other");
        String otherPath = "/api/v1/weddings/" + api.createWedding(other).id();

        assertThat(api.get(other, otherPath + "/imports/" + batch).status()).isEqualTo(404);
        assertThat(api.get(other, otherPath + "/imports/" + batch + "/rows").status()).isEqualTo(404);
        assertThat(api.postJson(other, otherPath + "/imports/" + batch + "/commit", Map.of("version", 0),
                Map.of("Idempotency-Key", "foreign")).status()).isEqualTo(404);
        assertThat(api.delete(other, otherPath + "/imports/" + batch).status()).isEqualTo(404);

        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE idem_key = 'foreign'")).isZero();
        assertThat(rows("SELECT status, version::text AS v FROM guest.import_batch WHERE id = ?", batch))
                .containsExactly(Map.of("status", "PREVIEWED", "v", "0"));
    }

    /** A stored VALID row that no longer validates (rules changed since the upload) → 409 OUTDATED, not 500. */
    @Test
    void anOutdatedPreviewIsNotCommittable() throws Exception {
        UUID batch = upload("The Levis,Dana\n");
        update("UPDATE guest.import_batch SET preview = jsonb_set(preview, '{rows,0,values,first_name}', 'null') "
                + "WHERE id = ?", batch);

        Response outdated = commit(editor, batch, 0, List.of(), "outdated");

        assertThat(outdated.status()).isEqualTo(409);
        assertThat(outdated.problem()).isEqualTo("import-not-committable");
        assertThat(outdated.text("importStatus")).isEqualTo("OUTDATED");
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
    }

    /** CONCURRENCY §9: a failure late in the commit rolls back everything, the idempotency row included. */
    @Test
    void theCommitIsAllOrNothing() throws Exception {
        update("INSERT INTO guest.tag (wedding_id, name) SELECT ?, 'tag ' || g FROM generate_series(1, 199) AS g",
                wedding);
        UUID batch = upload("The Levis,Dana,,,,,,New tag,,,,\n", HEADER);
        assertThat(api.postJson(owner, path + "/tags", Map.of("name", "Taken last")).status()).isEqualTo(201);

        Response refused = commit(editor, batch, 0, List.of(), "cap");

        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.fieldErrors()).containsExactly(Map.entry("", "LIMIT_REACHED"));
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM guest.tag WHERE wedding_id = ?", wedding)).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE wedding_id = ?", wedding)).isZero();
        assertThat(rows("SELECT status FROM guest.import_batch WHERE id = ?", batch))
                .containsExactly(Map.of("status", "PREVIEWED"));

        // The preview already flags rows whose new tags would pass the cap.
        UUID flagged = upload("The Cohens,Noa,,,,,,Another,,,,\n", HEADER);
        JsonNode row = api.get(editor, path + "/imports/" + flagged + "/rows").body().get("items").get(0);
        assertThat(errors(row)).containsExactly("tags:LIMIT_REACHED");
    }

    /** Two commits of one batch with different keys: the second waits on the batch lock, then replays the result. */
    @Test
    void concurrentCommitsCreateTheGuestsOnce() throws Exception {
        UUID batch = upload("The Levis,Dana\nThe Cohens,Noa\n");

        List<Response> results = whileBatchIsHeld(batch,
                () -> commit(editor, batch, 0, List.of(), "race-1"),
                () -> commit(owner, batch, 0, List.of(), "race-2"));

        assertThat(results).extracting(Response::status).containsExactly(200, 200);
        assertThat(results.get(1).body()).isEqualTo(results.get(0).body());
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(2);
    }

    /** The same key twice at once: the duplicate waits on the key's row, then replays (D-33). */
    @Test
    void aConcurrentDuplicateWithTheSameKeyReplays() throws Exception {
        UUID batch = upload("The Levis,Dana\n");

        List<Response> results = whileBatchIsHeld(batch,
                () -> commit(editor, batch, 0, List.of(), "same"),
                () -> commit(editor, batch, 0, List.of(), "same"));

        assertThat(results).extracting(Response::status).containsExactly(200, 200);
        assertThat(results.get(1).body()).isEqualTo(results.get(0).body());
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(1);
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private void assertFileProblem(byte[] file, String code) throws Exception {
        Response response = api.upload(editor, path + "/imports", file);
        assertThat(response.status()).as(code).isEqualTo(400);
        assertThat(response.code()).as(code).isEqualTo(code);
        assertThat(response.fieldErrors()).as(code).containsExactly(Map.entry("/file", code));
    }

    private UUID upload(String rows) throws Exception {
        return upload(rows, "household,first_name\n");
    }

    private UUID upload(String rows, String header) throws Exception {
        Response created = api.upload(editor, path + "/imports", bytes(header + rows));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private Response commit(User user, UUID batch, long version, List<Integer> excluded, String key)
            throws Exception {
        return api.postJson(user, path + "/imports/" + batch + "/commit",
                Map.of("version", version, "excludedRows", excluded), Map.of("Idempotency-Key", key));
    }

    private UUID existingGuest(String first, String last) throws Exception {
        UUID household = api.postJson(owner, path + "/households", Map.of("displayName", "Existing")).id();
        return api.postJson(owner, path + "/guests", Map.of("householdId", household, "firstName", first,
                "lastName", last)).id();
    }

    private static void expire(UUID batch) throws Exception {
        update("UPDATE guest.import_batch SET created_at = now() - interval '25 hours', "
                + "expires_at = now() - interval '1 hour' WHERE id = ?", batch);
    }

    private static List<String> errors(JsonNode row) {
        List<String> out = new ArrayList<>();
        row.get("errors").forEach(e -> out.add(e.get("column").asString() + ":" + e.get("code").asString()));
        return out;
    }

    private static Map<String, String> row(String... keysAndValues) {
        Map<String, String> row = new java.util.HashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            row.put(keysAndValues[i], keysAndValues[i + 1]);
        }
        return row;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @SafeVarargs
    private List<Response> whileBatchIsHeld(UUID batch, Callable<Response>... calls) throws Exception {
        try (Connection holder = PostgresTestContainer.connectAsSuperuser()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT 1 FROM guest.import_batch WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, batch);
                lock.executeQuery().close();
            }
            List<Future<Response>> futures = new ArrayList<>();
            Instant deadline = Instant.now().plus(Duration.ofSeconds(4));
            for (Callable<Response> call : calls) {
                futures.add(pool.submit(call));
                awaitWaiters(futures.size(), deadline);
            }
            holder.commit();
            List<Response> results = new ArrayList<>();
            for (Future<Response> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private static void awaitWaiters(int waiters, Instant deadline) throws Exception {
        while (count("""
                SELECT count(DISTINCT a.pid)
                  FROM pg_catalog.pg_stat_activity a
                 WHERE a.application_name = 'wf-app' AND a.wait_event_type = 'Lock'
                """) < waiters) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("requests not waiting");
            }
            Thread.sleep(20);
        }
    }
}
