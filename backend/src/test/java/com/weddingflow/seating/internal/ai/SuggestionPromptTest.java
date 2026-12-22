package com.weddingflow.seating.internal.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;

/** The prompt the AI sees (D-102: aliases only) and how its reply maps back (SEAT-20). */
class SuggestionPromptTest {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final JsonMapper json = JsonMapper.builder().build();

    private final UUID h1 = UUID.randomUUID();
    private final UUID h2 = UUID.randomUUID();
    private final UUID g1 = UUID.randomUUID();
    private final UUID g2 = UUID.randomUUID();
    private final UUID g3 = UUID.randomUUID();
    private final UUID baby = UUID.randomUUID();
    private final UUID tag = UUID.randomUUID();
    private final UUID t1 = UUID.randomUUID();
    private final UUID t2 = UUID.randomUUID();
    private final UUID floor = UUID.randomUUID();

    private SeatingModel model() {
        Map<UUID, Guest> guests = new LinkedHashMap<>();
        guests.put(g1, new Guest(g1, h1, Set.of(tag), AgeGroup.ADULT, true));
        guests.put(g2, new Guest(g2, h1, Set.of(tag), AgeGroup.ADULT, true));
        guests.put(baby, new Guest(baby, h1, Set.of(), AgeGroup.INFANT, false));
        guests.put(g3, new Guest(g3, h2, Set.of(), AgeGroup.ADULT, true));
        return new SeatingModel(guests,
                List.of(new Table(t1, 1, 10, TableShape.ROUND, 0, 0, true),
                        new Table(t2, 2, 8, TableShape.RECT, 900, 0, false)),
                List.of(new Area(floor, VenueItemKind.DANCE_FLOOR, null, 0, 300, 400, 400)),
                Map.of(g3, t2), Set.of(g1, g2, baby),
                List.of(new Rule(RuleKind.APART, new Subject(SubjectType.HOUSEHOLD, h1),
                        new Subject(SubjectType.GUEST, g3))),
                List.of(new Pin(new Subject(SubjectType.TAG, tag), null, floor)));
    }

    private SuggestionPrompt prompt() {
        return SuggestionPrompt.build(model(), SuggestionMode.FILL_EMPTY, Map.of(tag, "School friends"),
                "Keep the families near the dance floor.", json);
    }

    @Test
    void the_request_carries_aliases_and_never_a_real_id() {
        AdvisorRequest request = prompt().request();

        assertThat(UUID_TEXT.matcher(request.userContent()).find()).isFalse();
        assertThat(request.systemPrompt()).isEqualTo(SuggestionPrompt.SYSTEM_PROMPT);
        assertThat(request.toString()).doesNotContain("School friends").doesNotContain("dance floor.");
    }

    @Test
    void the_plan_json_has_every_input_the_ai_needs() {
        SuggestionPrompt prompt = prompt();
        String content = prompt.request().userContent();
        JsonNode plan = json.readTree(content.substring(content.indexOf('{')));

        assertThat(plan.get("tables")).hasSize(2);
        JsonNode table2 = plan.get("tables").get(1);
        assertThat(table2.get("number").asInt()).isEqualTo(2);
        assertThat(table2.get("freeSeats").asInt()).isEqualTo(7);           // g3 is seated there
        assertThat(plan.get("tags").get(0).get("name").asString()).isEqualTo("School friends");
        assertThat(plan.get("seated")).hasSize(1);
        assertThat(plan.get("toSeat")).hasSize(3);
        assertThat(plan.get("households")).hasSize(2);
        assertThat(plan.get("rules").get(0).get("kind").asString()).isEqualTo("APART");
        assertThat(plan.get("pins").get(0).get("nearTables").get(0).asString()).isEqualTo(prompt.tableAlias(t1));
        assertThat(plan.get("venueItems").get(0).get("kind").asString()).isEqualTo("DANCE_FLOOR");
        assertThat(plan.get("instructions").asString()).isEqualTo("Keep the families near the dance floor.");
        JsonNode infant = null;
        for (JsonNode g : plan.get("toSeat")) {
            if (g.get("id").asString().equals(prompt.guestAlias(baby))) {
                infant = g;
            }
        }
        assertThat(infant).isNotNull();
        assertThat(infant.get("takesSeat").asBoolean()).isFalse();
        assertThat(infant.get("ageGroup").asString()).isEqualTo("INFANT");
    }

    @Test
    void relations_go_as_codes_relation_type_names_as_written_and_links_as_alias_pairs_D116() {
        UUID army = UUID.randomUUID();
        Map<UUID, Guest> guests = new LinkedHashMap<>();
        guests.put(g1, new Guest(g1, h1, Set.of(), AgeGroup.ADULT, true, GuestSide.BRIDE, RelationCategory.FAMILY,
                null, Closeness.IMMEDIATE));
        guests.put(g2, new Guest(g2, h2, Set.of(), AgeGroup.ADULT, true, GuestSide.GROOM, RelationCategory.FRIENDS,
                army, null));
        guests.put(g3, new Guest(g3, h2, Set.of(), AgeGroup.ADULT, true));
        SeatingModel model = new SeatingModel(guests, List.of(new Table(t1, 1, 10, TableShape.ROUND, 0, 0, true)),
                List.of(), Map.of(), Set.of(g1, g2, g3), List.of(), List.of(), List.of(),
                List.of(new SeatingModel.Link(g1, g2)));

        SuggestionPrompt prompt = SuggestionPrompt.build(model, SuggestionMode.FILL_EMPTY, Map.of(),
                Map.of(army, "Army"), null, json);
        String content = prompt.request().userContent();
        JsonNode plan = json.readTree(content.substring(content.indexOf('{')));

        assertThat(UUID_TEXT.matcher(content).find()).isFalse();
        assertThat(plan.get("relationTypes")).hasSize(1);
        assertThat(plan.get("relationTypes").get(0).get("id").asString()).isEqualTo("R1");
        assertThat(plan.get("relationTypes").get(0).get("name").asString()).isEqualTo("Army");
        assertThat(plan.get("relationTypes").get(0).get("category").asString()).isEqualTo("FRIENDS");
        assertThat(plan.get("links")).hasSize(1);
        assertThat(List.of(plan.get("links").get(0).get(0).asString(), plan.get("links").get(0).get(1).asString()))
                .containsExactlyInAnyOrder(prompt.guestAlias(g1), prompt.guestAlias(g2));
        Map<String, JsonNode> byAlias = new LinkedHashMap<>();
        plan.get("toSeat").forEach(g -> byAlias.put(g.get("id").asString(), g));
        JsonNode bride = byAlias.get(prompt.guestAlias(g1));
        assertThat(bride.get("side").asString()).isEqualTo("BRIDE");
        assertThat(bride.get("relation").asString()).isEqualTo("FAMILY");
        assertThat(bride.get("closeness").asString()).isEqualTo("IMMEDIATE");
        assertThat(bride.get("relationType").asString()).isEmpty();
        assertThat(byAlias.get(prompt.guestAlias(g2)).get("relationType").asString()).isEqualTo("R1");
        assertThat(byAlias.get(prompt.guestAlias(g3)).get("side").asString()).isEmpty();
        assertThat(prompt.request().toString()).doesNotContain("Army");
        assertThat(prompt.text("R1 sit together", 300)).isEqualTo("\"Army\" sit together");
        assertThat(prompt.text("R7 sit together", 300)).as("an unknown alias").doesNotContain("R7");
    }

    @Test
    void the_reply_maps_back_to_real_ids_and_drops_unknown_or_repeated_aliases() {
        SuggestionPrompt prompt = prompt();
        String a1 = prompt.guestAlias(g1);
        String a2 = prompt.guestAlias(g2);
        String table1 = prompt.tableAlias(t1);
        AdvisorReply reply = new AdvisorReply(
                List.of(new AdvisorReply.Assignment(a1, table1), new AdvisorReply.Assignment(" " + a2 + " ", table1),
                        new AdvisorReply.Assignment(a1, prompt.tableAlias(t2)),       // second seat: dropped
                        new AdvisorReply.Assignment("G99", table1),                    // unknown guest
                        new AdvisorReply.Assignment(prompt.guestAlias(baby), "T42")),  // unknown table
                List.of(new AdvisorReply.Unplaced(prompt.guestAlias(baby), "Sits with " + a1 + " at " + table1)),
                List.of(new AdvisorReply.TableNote(table1, "K1 together near V1")),
                "Everyone from H1 is at " + table1 + ".", AdvisorReply.Usage.NONE);

        SuggestionPrompt.Mapped mapped = prompt.map(reply);

        assertThat(mapped.proposed()).containsExactly(entry(g1, t1), entry(g2, t1));
        assertThat(mapped.droppedAliases()).isEqualTo(3);
        assertThat(mapped.unplacedNotes().get(baby)).contains("⟦G:" + g1 + "⟧").doesNotContain("Guest");
        assertThat(shown(mapped.unplacedNotes().get(baby), Map.of(t1, 1))).isEqualTo("Sits with a guest at Table 1");
        assertThat(mapped.tableNotes()).containsEntry(t1, "\"School friends\" together near dance floor");
        assertThat(shown(mapped.summary(), Map.of(t1, 1))).isEqualTo("Everyone from a household is at Table 1.");
    }

    /** D-115: a model whose suggestion may add tables; t2 was created from the tag and t1 is the couple's. */
    private SeatingModel modelWithSlots(UUID s1, UUID s2) {
        SeatingModel base = model();
        List<Table> tables = List.of(new Table(t1, 1, 10, TableShape.ROUND, 0, 0, true, null, true),
                new Table(t2, 2, 8, TableShape.RECT, 900, 0, false, tag, false));
        return new SeatingModel(base.guests(), tables, base.areas(), base.fixed(), base.movable(), base.rules(),
                base.pins(), List.of(new Table(s1, 3, 10, TableShape.ROUND, 200, 200, false),
                new Table(s2, 4, 10, TableShape.ROUND, 3000, 3000, false)));
    }

    @Test
    void new_tables_removals_and_raises_are_offered_with_aliases_only() {
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        SuggestionPrompt prompt = SuggestionPrompt.build(modelWithSlots(s1, s2), SuggestionMode.START_OVER,
                Map.of(tag, "School friends"), null, json);
        String content = prompt.request().userContent();
        JsonNode plan = json.readTree(content.substring(content.indexOf('{')));

        assertThat(UUID_TEXT.matcher(content).find()).isFalse();
        assertThat(plan.get("newTableCapacity").asInt()).isEqualTo(10);
        assertThat(plan.get("maxCapacity").asInt()).isEqualTo(30);
        assertThat(plan.get("newTables")).hasSize(2);                       // 2 seats to fill: 1 table + 2 spare, capped
        assertThat(plan.get("newTables").get(0).get("id").asString()).isEqualTo("N1");
        assertThat(plan.get("newTables").get(0).get("number").asInt()).isEqualTo(3);
        assertThat(plan.get("newTables").get(0).get("x").asInt()).isEqualTo(200);
        JsonNode coupleTable = plan.get("tables").get(0);
        JsonNode tagTable = plan.get("tables").get(1);
        assertThat(coupleTable.get("removable").asBoolean()).as("named and the couple's").isFalse();
        assertThat(coupleTable.get("fromTag").asString()).isEmpty();
        assertThat(tagTable.get("removable").asBoolean()).as("g3 is seated there").isFalse();
        assertThat(tagTable.get("fromTag").asString()).isEqualTo("K1");
        // the pin near the dance floor (0,300 400×400) allows the new table at (200,200), not the far one
        assertThat(plan.get("pins").get(0).get("nearTables")).extracting(JsonNode::asString)
                .contains("N1").doesNotContain("N2");
        assertThat(prompt.request().systemPrompt()).contains("newTables", "removeTables", "capacityChanges",
                "friends table");
    }

    @Test
    void table_changes_in_the_reply_map_back_and_unknown_aliases_are_dropped() {
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        SuggestionPrompt prompt = SuggestionPrompt.build(modelWithSlots(s1, s2), SuggestionMode.START_OVER,
                Map.of(tag, "School friends"), null, json);
        AdvisorReply reply = new AdvisorReply(
                List.of(new AdvisorReply.Assignment(prompt.guestAlias(g1), "N1"),
                        new AdvisorReply.Assignment(prompt.guestAlias(g2), "N1")),
                List.of(), List.of(new AdvisorReply.TableNote("N1", "New Table for K1")), "N1 is new.",
                List.of("N1", "N9", "N1"), List.of(prompt.tableAlias(t2), "T77"),
                List.of(new AdvisorReply.CapacityChange("N1", 12), new AdvisorReply.CapacityChange("T1", null),
                        new AdvisorReply.CapacityChange("X5", 9)),
                AdvisorReply.Usage.NONE);

        SuggestionPrompt.Mapped mapped = prompt.map(reply);

        assertThat(mapped.proposed()).containsExactly(entry(g1, s1), entry(g2, s1));
        assertThat(mapped.newTables()).containsExactly(s1);
        assertThat(mapped.removals()).containsExactly(t2);
        assertThat(mapped.capacities()).containsExactly(entry(s1, 12));
        assertThat(mapped.droppedAliases()).isEqualTo(4);                  // N9, T77, T1 without a number, X5
        assertThat(mapped.tableNotes()).containsEntry(s1, "New Table for \"School friends\"");
        assertThat(shown(mapped.summary(), Map.of(s1, 3))).isEqualTo("Table 3 is new.");
        assertThat(mapped.proposal().newTables()).containsExactly(s1);
    }

    @Test
    void a_reply_without_the_table_change_fields_still_parses() {
        AdvisorReply reply = ReplyJson.parse("""
                {"assignments":[{"guest":"G1","table":"T1"}],"unplaced":[],"tableNotes":[],"summary":"s"}
                """, AdvisorReply.Usage.NONE, json);
        AdvisorReply withChanges = ReplyJson.parse("""
                {"assignments":[],"unplaced":[],"tableNotes":[],"summary":"s","newTables":["N1"],
                 "removeTables":["T2"],"capacityChanges":[{"table":"T1","capacity":12},{"table":"T3","capacity":"x"}]}
                """, AdvisorReply.Usage.NONE, json);

        assertThat(reply.newTables()).isEmpty();
        assertThat(reply.capacityChanges()).isEmpty();
        assertThat(withChanges.newTables()).containsExactly("N1");
        assertThat(withChanges.removeTables()).containsExactly("T2");
        assertThat(withChanges.capacityChanges()).containsExactly(new AdvisorReply.CapacityChange("T1", 12),
                new AdvisorReply.CapacityChange("T3", null));
    }

    @Test
    void a_new_table_s_shape_maps_back_and_an_unknown_shape_or_alias_is_ignored() {
        UUID s1 = UUID.randomUUID();
        UUID s2 = UUID.randomUUID();
        SuggestionPrompt prompt = SuggestionPrompt.build(modelWithSlots(s1, s2), SuggestionMode.START_OVER,
                Map.of(tag, "School friends"), null, json);
        AdvisorReply reply = ReplyJson.parse("""
                {"assignments":[],"unplaced":[],"tableNotes":[],"summary":"s",
                 "newTables":[{"table":"N1","shape":"RECT"},{"table":"N2","shape":"OVAL"},{"table":"N9","shape":"RECT"}],
                 "removeTables":[],"capacityChanges":[]}
                """, AdvisorReply.Usage.NONE, json);

        SuggestionPrompt.Mapped mapped = prompt.map(reply);

        assertThat(reply.newTables()).containsExactly("N1", "N2", "N9");
        assertThat(mapped.newTables()).containsExactly(s1, s2);
        assertThat(mapped.shapes()).containsExactly(entry(s1, TableShape.RECT));
        assertThat(prompt.request().systemPrompt()).contains("RECT", "sized to fit",
                "never claim a shape, a size or a seat your answer doesn't set");
    }

    @Test
    void ai_text_is_cleaned_and_capped() {
        SuggestionPrompt prompt = prompt();

        assertThat(shown(prompt.text("a\u0000b\u202Ec\tG1 ⟦G:x⟧", 300), Map.of())).isEqualTo("a b c a guest G:x");
        String longText = "x".repeat(SuggestionPrompt.NOTE_MAX + 50);
        String capped = prompt.text(longText, SuggestionPrompt.NOTE_MAX);
        assertThat(capped).hasSize(SuggestionPrompt.NOTE_MAX).endsWith("…");
    }

    @Test
    @SuppressWarnings("unchecked")
    void the_reply_schema_is_strict() {
        Map<String, Object> schema = SuggestionPrompt.replySchema();

        assertThat(schema).containsEntry("type", "object").containsEntry("additionalProperties", false);
        assertThat((List<Object>) schema.get("required"))
                .containsExactly("assignments", "capacityChanges", "moveNotes", "newTables", "removeTables",
                        "summary", "tableNotes", "unplaced");
        String text = json.writeValueAsString(schema);
        assertThat(text.split("\"additionalProperties\":false", -1)).hasSize(8);   // root + 6 item objects
        assertThat(text).contains("\"enum\":[\"ROUND\",\"RECT\"]");                 // D-120 (c): a new table's shape
    }

    @Test
    void rules_and_pins_whose_subjects_are_gone_are_left_out() {
        SeatingModel base = model();
        SeatingModel model = new SeatingModel(base.guests(), base.tables(), base.areas(), base.fixed(),
                base.movable(), List.of(new Rule(RuleKind.TOGETHER, new Subject(SubjectType.GUEST, UUID.randomUUID()),
                new Subject(SubjectType.GUEST, g1))),
                List.of(new Pin(new Subject(SubjectType.GUEST, g1), null, UUID.randomUUID())));

        String content = SuggestionPrompt.build(model, SuggestionMode.START_OVER, Map.of(), null, json)
                .request().userContent();
        JsonNode plan = json.readTree(content.substring(content.indexOf('{')));

        assertThat(plan.get("rules")).isEmpty();
        assertThat(plan.get("pins")).isEmpty();
        assertThat(plan.get("instructions").asString()).isEmpty();
    }

    /** The stored text as the couple reads it, with unknown names (generic words) and these table numbers. */
    private static String shown(String stored, Map<UUID, Integer> numbers) {
        return NoteText.resolve(stored, kind -> id -> kind == NoteText.Kind.TABLE && numbers.containsKey(id)
                ? "Table " + numbers.get(id) : null, 2000);
    }
}
