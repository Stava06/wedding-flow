package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.FloorSpots.Box;
import com.weddingflow.seating.internal.domain.FloorSpots.Spot;

/** D-115: where the AI suggestion's new tables go on the floor map. */
class FloorSpotsTest {

    @Test
    void an_empty_map_fills_the_first_row_left_to_right() {
        assertThat(FloorSpots.free(List.of(), 3)).containsExactly(new Spot(0, 0), new Spot(200, 0), new Spot(400, 0));
    }

    @Test
    void tables_and_venue_items_are_avoided() {
        List<Box> occupied = List.of(Box.table(0, 0), Box.table(210, 0),
                new Box(400, 0, 800, 300, 0));                          // a dance floor over columns 2–5, rows 0–1

        List<Spot> spots = FloorSpots.free(occupied, 4);

        assertThat(spots).containsExactly(new Spot(1200, 0), new Spot(1400, 0), new Spot(0, 200), new Spot(200, 200));
    }

    @Test
    void a_turned_item_blocks_its_bounding_box() {
        // 600 × 100 turned 90° about its centre (300, 50): it covers x 250…350, y −250…350.
        List<Spot> spots = FloorSpots.free(List.of(new Box(0, 0, 600, 100, 90)), 2);

        assertThat(spots).doesNotContain(new Spot(200, 0), new Spot(200, 200));
        assertThat(spots).first().isEqualTo(new Spot(0, -400));
    }

    @Test
    void the_search_starts_at_the_left_edge_of_what_is_on_the_map() {
        List<Spot> spots = FloorSpots.free(List.of(Box.table(-1000, 0)), 1);

        assertThat(spots).containsExactly(new Spot(-800, 0));
    }

    @Test
    void nearest_takes_the_free_cells_closest_to_the_anchor_D116() {
        List<Box> occupied = List.of(Box.table(1000, 1000), Box.table(1200, 1000));

        List<Spot> spots = FloorSpots.nearest(occupied, 1000, 1000, 3);

        assertThat(spots).containsExactly(new Spot(1000, 800), new Spot(800, 1000), new Spot(1000, 1200));
    }

    @Test
    void nearest_never_goes_left_of_or_above_the_origin_D116() {
        List<Spot> spots = FloorSpots.nearest(List.of(Box.table(0, 0)), 0, 0, 3);

        assertThat(spots).containsExactly(new Spot(200, 0), new Spot(0, 200), new Spot(200, 200));
    }
}
