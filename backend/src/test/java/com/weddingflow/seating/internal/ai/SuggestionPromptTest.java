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
        assertThat(mapped.unplacedNotes()).containsEntry(baby, "Sits with a guest at Table 1");
        assertThat(mapped.tableNotes()).containsEntry(t1, "\"School friends\" together near dance floor");
        assertThat(mapped.summary()).isEqualTo("Everyone from a household is at Table 1.");
    }

    @Test
    void ai_text_is_cleaned_and_capped() {
        SuggestionPrompt prompt = prompt();

        assertThat(prompt.text("a\u0000b\u202Ec\tG1", 300)).isEqualTo("a b c a guest");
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
                .containsExactly("assignments", "summary", "tableNotes", "unplaced");
        String text = json.writeValueAsString(schema);
        assertThat(text.split("\"additionalProperties\":false", -1)).hasSize(5);   // root + 3 item objects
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
}
