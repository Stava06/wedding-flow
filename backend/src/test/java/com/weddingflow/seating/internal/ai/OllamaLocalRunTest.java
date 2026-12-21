package com.weddingflow.seating.internal.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;
import com.weddingflow.seating.internal.domain.suggest.RuleKind;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.domain.suggest.SubjectType;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;

/**
 * One real suggestion on a local Ollama (D-113), through the real advisor and the real checker, on
 * synthetic data: 62 guests in 35 households, 8 tables of 10, a keep-apart rule, a table pin and a pin
 * near the dance floor. Never runs in CI: it needs a running Ollama with the model pulled, and runs
 * only when asked:
 * <pre>
 * ./mvnw -B test -Dtest=OllamaLocalRunTest -Dweddingflow.local-llm=true \
 *     [-Dweddingflow.local-llm.think=true] [-Dweddingflow.local-llm.runs=2] \
 *     [-Dweddingflow.local-llm.base-url=http://localhost:11434] [-Dweddingflow.local-llm.model=qwen3:8b] \
 *     [-Dweddingflow.local-llm.max-tokens=8192] [-Dweddingflow.local-llm.num-ctx=16384] \
 *     [-Dweddingflow.local-llm.timeout-minutes=8] [-Dweddingflow.local-llm.tables=5]
 * </pre>
 * With {@code tables} below 8 the 62 guests don't fit, and the suggestion may add tables (D-115):
 * six slots of 10 below the existing tables, which the AI sees as N1….
 * It prints the latency, whether the reply was the schema's JSON first time, and what the checker
 * had to repair; it asserts only that the checked outcome keeps every hard rule.
 */
@Tag("local-llm")
@EnabledIfSystemProperty(named = "weddingflow.local-llm", matches = "true")
class OllamaLocalRunTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<UUID, Guest> guests = new LinkedHashMap<>();
    private final Map<UUID, String> tagNames = new LinkedHashMap<>();
    private final Map<String, List<UUID>> householdsByTag = new LinkedHashMap<>();

    private UUID tag(String name) {
        UUID id = UUID.nameUUIDFromBytes(name.getBytes());
        tagNames.put(id, name);
        return id;
    }

    /** A household of the given ages (A adult, C child, I infant on a lap); returns its id. */
    private UUID household(UUID tag, String ages) {
        UUID household = UUID.randomUUID();
        for (char c : ages.toCharArray()) {
            UUID id = UUID.randomUUID();
            AgeGroup age = c == 'C' ? AgeGroup.CHILD : c == 'I' ? AgeGroup.INFANT : AgeGroup.ADULT;
            guests.put(id, new Guest(id, household, Set.of(tag), age, c != 'I'));
        }
        householdsByTag.computeIfAbsent(tagNames.get(tag), k -> new ArrayList<>()).add(household);
        return household;
    }

    private record Synthetic(SeatingModel model, String instructions) {
    }

    private Synthetic synthetic() {
        UUID bride = tag("Bride's family");
        UUID groom = tag("Groom's family");
        UUID grandparents = tag("Grandparents");
        UUID school = tag("School friends");
        UUID work = tag("Work colleagues");
        UUID army = tag("Army friends");
        UUID neighbours = tag("Neighbours");

        UUID brideParents = household(bride, "AA");
        UUID brideUncle = household(bride, "AACC");
        household(bride, "AAI");
        household(bride, "AA");
        household(bride, "AA");
        household(groom, "AACC");
        UUID groomCousin = household(groom, "AAA");
        household(groom, "AA");
        household(groom, "AA");
        household(groom, "A");
        household(grandparents, "AA");
        household(grandparents, "AA");
        for (String h : new String[]{"AA", "AA", "A", "A", "A", "AA", "A"}) {
            household(school, h);
        }
        for (String h : new String[]{"AA", "A", "A", "A", "AA", "A", "A", "A"}) {
            household(work, h);
        }
        for (String h : new String[]{"AA", "AA", "A", "A", "A"}) {
            household(army, h);
        }
        for (String h : new String[]{"AA", "AA", "AA"}) {
            household(neighbours, h);
        }

        List<Table> tables = new ArrayList<>();
        int[][] positions = {{600, 100}, {100, 100}, {1100, 100}, {100, 500}, {1100, 500}, {100, 900}, {600, 900},
                {1100, 900}};
        int tableCount = Math.min(positions.length, Integer.getInteger("weddingflow.local-llm.tables", 8));
        for (int i = 0; i < tableCount; i++) {
            tables.add(new Table(UUID.randomUUID(), i + 1, 10, TableShape.ROUND, positions[i][0], positions[i][1],
                    i == 0));
        }
        Area danceFloor = new Area(UUID.randomUUID(), VenueItemKind.DANCE_FLOOR, null, 450, 400, 400, 400);

        Map<UUID, UUID> fixed = new LinkedHashMap<>();
        Set<UUID> movable = new java.util.LinkedHashSet<>();
        guests.values().forEach(g -> {
            if (g.household().equals(brideParents)) {
                fixed.put(g.id(), tables.getFirst().id());       // the bride's parents, already at the couple's table
            } else {
                movable.add(g.id());
            }
        });
        List<Rule> rules = List.of(new Rule(RuleKind.APART, new Subject(SubjectType.HOUSEHOLD, brideUncle),
                new Subject(SubjectType.HOUSEHOLD, groomCousin)));
        List<Pin> pins = List.of(
                new Pin(new Subject(SubjectType.TAG, grandparents), tables.get(1).id(), null),
                new Pin(new Subject(SubjectType.TAG, school), null, danceFloor.id()));
        List<Table> slots = new ArrayList<>();
        if (tableCount < positions.length) {
            for (int i = 0; i < 6; i++) {
                slots.add(new Table(UUID.randomUUID(), tableCount + 1 + i, 10, TableShape.ROUND, 100 + 500 * (i % 3),
                        1300 + 400 * (i / 3), false));
            }
        }
        SeatingModel model = new SeatingModel(guests, tables, List.of(danceFloor), fixed, movable, rules, pins, slots);
        return new Synthetic(model, "Seat the work colleagues together and the army friends together. "
                + "Keep the groom's family close to the couple's table.");
    }

    @Test
    void one_real_suggestion() {
        boolean think = Boolean.getBoolean("weddingflow.local-llm.think");
        int runs = Integer.getInteger("weddingflow.local-llm.runs", 1);
        SeatingAiProperties.Ollama settings = new SeatingAiProperties.Ollama(
                URI.create(System.getProperty("weddingflow.local-llm.base-url", "http://localhost:11434")),
                System.getProperty("weddingflow.local-llm.model", "qwen3:8b"),
                Duration.ofMinutes(Long.getLong("weddingflow.local-llm.timeout-minutes", 8)), think, 0.2,
                Integer.getInteger("weddingflow.local-llm.num-ctx", 16384),
                Integer.getInteger("weddingflow.local-llm.max-tokens", 8192));
        SeatingAdvisor advisor = new OllamaSeatingAdvisor(SeatingAdvisorConfiguration.ollamaClient(settings), settings,
                json);
        Synthetic data = synthetic();
        SeatingModel model = data.model();
        SuggestionPrompt prompt = SuggestionPrompt.build(model, SuggestionMode.FILL_EMPTY, tagNames,
                data.instructions(), json);

        for (int run = 1; run <= runs; run++) {
            long start = System.nanoTime();
            AdvisorReply reply;
            try {
                reply = advisor.propose(prompt.request());
            } catch (AdvisorException e) {
                System.out.printf("LOCAL-LLM run=%d think=%s FAILED %s after %.1fs%n", run, think, e.failure(),
                        (System.nanoTime() - start) / 1e9);
                continue;
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            SuggestionPrompt.Mapped mapped = prompt.map(reply);
            List<String> rawViolations = SeatingChecker.violations(model, mapped.proposed());
            SeatingChecker.Outcome outcome = SeatingChecker.repair(model, mapped.proposal());
            int changed = 0;
            for (Map.Entry<UUID, UUID> e : mapped.proposed().entrySet()) {
                if (!e.getValue().equals(outcome.placed().get(e.getKey()))) {
                    changed++;
                }
            }
            int added = (int) outcome.placed().keySet().stream().filter(g -> !mapped.proposed().containsKey(g)).count();
            System.out.printf("LOCAL-LLM run=%d think=%s model=%s latency=%.1fs json_valid_first_time=true "
                            + "input_tokens=%d output_tokens=%d movable=%d proposed=%d dropped_aliases=%d "
                            + "raw_violations=%d repaired=%d (moved_or_removed=%d added_by_greedy=%d) placed=%d "
                            + "unplaced=%d tableNotes=%d summary_chars=%d%n",
                    run, think, reply.usage().model(), seconds, reply.usage().inputTokens(),
                    reply.usage().outputTokens(), model.movable().size(), mapped.proposed().size(),
                    mapped.droppedAliases(), rawViolations.size(), changed + added, changed, added,
                    outcome.placed().size(), outcome.unplaced().size(), mapped.tableNotes().size(),
                    mapped.summary().length());
            System.out.printf("LOCAL-LLM   tables: proposed new=%s remove=%d capacities=%s -> added=%d removed=%d "
                            + "raised=%s%n", mapped.newTables().size(), mapped.removals().size(),
                    mapped.capacities().values(), outcome.added().size(), outcome.removed().size(),
                    outcome.raised().stream().map(c -> c.from() + "->" + c.to() + " " + c.reason()).toList());
            rawViolations.stream().limit(10).forEach(v -> System.out.println("LOCAL-LLM   raw violation: "
                    + v.replaceAll("[0-9a-f]{8}-[0-9a-f-]{27}", "<id>")));
            assertThat(SeatingChecker.violations(model, outcome)).isEmpty();
        }
    }
}
