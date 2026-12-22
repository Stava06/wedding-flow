package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import com.weddingflow.support.PostgresTestContainer;

/**
 * V21 (D-122): the one-time backfill of plus-ones' relations from their host. A database of its
 * own in the shared container (as {@link MigrationCommandIT}), migrated to V20 as {@code wf_owner},
 * seeded with synthetic rows of two weddings, migrated to V21; then the V21 script is run a second
 * time by hand and changes nothing.
 */
class PlusOneRelationBackfillIT {

    private final String database = "backfill_it_" + UUID.randomUUID().toString().replace("-", "");

    @BeforeEach
    void createEmptyDatabase() throws Exception {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + database + " OWNER wf_owner");
            s.execute("REVOKE ALL ON DATABASE " + database + " FROM PUBLIC");
            s.execute("GRANT CONNECT ON DATABASE " + database + " TO wf_app, wf_readonly");
        }
    }

    @AfterEach
    void dropDatabase() throws Exception {
        try (Connection c = PostgresTestContainer.connectAsSuperuser(); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void copiesTheHostsRelationToEmptyPlusOnesOnceAndOnlyWithinTheWedding() throws Exception {
        migrate("20");
        Ids ids = new Ids();
        try (Connection c = connectAsOwner()) {
            seed(c, ids);
        }

        migrate("21");
        try (Connection c = connectAsOwner()) {
            Map<String, Map<String, Object>> after = guests(c);
            assertThat(relations(after, "One")).as("copied from Avi").containsExactly("BRIDE", "FRIENDS", null, "IMMEDIATE");
            assertThat(version(after, "One")).isEqualTo(1);
            assertThat(relations(after, "Own")).as("has a value of its own").containsExactly(null, null, null, "EXTENDED");
            assertThat(version(after, "Own")).isZero();
            assertThat(relations(after, "Typed")).as("the host's relation type, same wedding")
                    .containsExactly("GROOM", null, ids.army.toString(), null);
            assertThat(relations(after, "Bare")).as("the host has nothing").containsExactly(null, null, null, null);
            assertThat(version(after, "Bare")).isZero();
            assertThat(relations(after, "Pool")).as("no host").containsExactly(null, null, null, null);
            assertThat(relations(after, "Erased")).as("erased: read-only").containsExactly(null, null, null, null);
            assertThat(relations(after, "Theirs")).as("the other wedding, from its own host")
                    .containsExactly("BOTH", "WORK", null, null);

            // Run again: a no-op.
            String script = new String(new ClassPathResource(
                    "db/migration/guest/V21__guest_plus_one_inherits_relation.sql").getContentAsByteArray(),
                    StandardCharsets.UTF_8);
            try (Statement s = c.createStatement()) {
                s.execute(script);
            }
            assertThat(guests(c)).as("the second run changes no row").isEqualTo(after);
        }
    }

    // ---- seed -------------------------------------------------------------------------------------

    static final class Ids {
        UUID army;
    }

    private static void seed(Connection c, Ids ids) throws Exception {
        UUID w1 = wedding(c, "one");
        UUID w2 = wedding(c, "two");
        ids.army = id(c, "INSERT INTO guest.relation_type (wedding_id, name, category) VALUES (?, 'Army', 'FRIENDS') "
                + "RETURNING id", w1);
        UUID h1 = household(c, w1);
        UUID avi = guest(c, w1, h1, "Avi", null, "BRIDE", "FRIENDS", null, "IMMEDIATE", false);
        guest(c, w1, h1, "One", avi, null, null, null, null, false);
        guest(c, w1, h1, "Own", avi, null, null, null, "EXTENDED", false);
        guest(c, w1, h1, "Erased", avi, null, null, null, null, true);
        UUID ben = guest(c, w1, h1, "Ben", null, "GROOM", null, ids.army, null, false);
        guest(c, w1, h1, "Typed", ben, null, null, null, null, false);
        UUID carmel = guest(c, w1, h1, "Carmel", null, null, null, null, null, false);
        guest(c, w1, h1, "Bare", carmel, null, null, null, null, false);
        guest(c, w1, h1, "Pool", null, null, null, null, null, false);
        UUID h2 = household(c, w2);
        UUID dana = guest(c, w2, h2, "Dana", null, "BOTH", "WORK", null, null, false);
        guest(c, w2, h2, "Theirs", dana, null, null, null, null, false);
    }

    private static UUID wedding(Connection c, String name) throws Exception {
        UUID user = id(c, "INSERT INTO identity.app_user (issuer, subject) VALUES ('https://idp.example.test', ?) "
                + "RETURNING id", name + "-" + UUID.randomUUID());
        UUID workspace = id(c, "INSERT INTO identity.workspace (name, personal_for_user_id) VALUES ('Mine', ?) "
                + "RETURNING id", user);
        return id(c, "INSERT INTO wedding.wedding (workspace_id, display_name, partner1_name, event_date, time_zone, "
                + "currency) VALUES (?, 'Our wedding', 'Partner', DATE '2027-06-01', 'Asia/Jerusalem', 'ILS') "
                + "RETURNING id", workspace);
    }

    private static UUID household(Connection c, UUID wedding) throws Exception {
        return id(c, "INSERT INTO guest.household (wedding_id, display_name) VALUES (?, 'The Levis') RETURNING id",
                wedding);
    }

    private static UUID guest(Connection c, UUID wedding, UUID household, String first, UUID bringer, String side,
                              String relation, UUID type, String closeness, boolean erased) throws Exception {
        return id(c, "INSERT INTO guest.guest (wedding_id, household_id, first_name, name_key, origin, "
                + "brought_by_guest_id, side, relation, relation_type_id, closeness, anonymized_at) "
                + "VALUES (?, ?, ?, lower(?), ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN now() END) RETURNING id",
                wedding, household, first, first, bringer == null && !"Pool".equals(first) ? "MANUAL" : "PLUS_ONE",
                bringer, side, relation, type, closeness, erased);
    }

    private static UUID id(Connection c, String sql, Object... params) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    // ---- read -------------------------------------------------------------------------------------

    private static Map<String, Map<String, Object>> guests(Connection c) throws Exception {
        Map<String, Map<String, Object>> out = new HashMap<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT first_name, side, relation, relation_type_id::text AS t, closeness, version, updated_at::text AS u"
                        + " FROM guest.guest")) {
            while (rs.next()) {
                Map<String, Object> row = new HashMap<>();
                for (String column : List.of("side", "relation", "t", "closeness", "version", "u")) {
                    row.put(column, rs.getObject(column));
                }
                out.put(rs.getString("first_name"), row);
            }
        }
        return out;
    }

    private static List<Object> relations(Map<String, Map<String, Object>> guests, String first) {
        Map<String, Object> row = guests.get(first);
        List<Object> out = new ArrayList<>();
        for (String column : List.of("side", "relation", "t", "closeness")) {
            out.add(row.get(column));
        }
        return out;
    }

    private static long version(Map<String, Map<String, Object>> guests, String first) {
        return ((Number) guests.get(first).get("version")).longValue();
    }

    // ---- Flyway -------------------------------------------------------------------------------------

    private String url() {
        return PostgresTestContainer.weddingflowJdbcUrl().replaceAll("/[^/]+$", "/" + database);
    }

    private Connection connectAsOwner() throws Exception {
        return DriverManager.getConnection(url(), "wf_owner", PostgresTestContainer.OWNER_PASSWORD);
    }

    /** As application.yml's spring.flyway, up to {@code target}. */
    private void migrate(String target) {
        Flyway.configure()
                .dataSource(url(), "wf_owner", PostgresTestContainer.OWNER_PASSWORD)
                .schemas("platform", "identity", "wedding", "guest", "invitation", "seating", "notification", "audit")
                .defaultSchema("platform")
                .createSchemas(true)
                .cleanDisabled(true)
                .outOfOrder(false)
                .locations("classpath:db/migration")
                .target(target)
                .load()
                .migrate();
    }
}
