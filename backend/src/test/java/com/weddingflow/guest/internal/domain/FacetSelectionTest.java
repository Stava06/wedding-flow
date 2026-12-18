package com.weddingflow.guest.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** The id-set algebra behind the guest list's facet filters (API.md §B4, LLD §3.3). */
class FacetSelectionTest {

    static final UUID A = UUID.randomUUID();
    static final UUID B = UUID.randomUUID();
    static final UUID C = UUID.randomUUID();

    @Test
    void anyOfAnEmptyListIsNoFilter() {
        assertThat(FacetSelection.anyOf(List.of())).isEqualTo(FacetSelection.ALL);
    }

    @Test
    void orOfIncludeAndExcludeIsAnExclude() {
        // ATTENDING = {A}, NO_ANSWER = everyone except {A, B}: together everyone except B.
        FacetSelection result = FacetSelection.only(Set.of(A)).or(FacetSelection.allExcept(Set.of(A, B)));
        assertThat(result).isEqualTo(FacetSelection.allExcept(Set.of(B)));
        assertThat(result.matches(A)).isTrue();
        assertThat(result.matches(B)).isFalse();
        assertThat(result.matches(C)).isTrue();
    }

    @Test
    void andOfIncludeAndExcludeIsAnInclude() {
        FacetSelection result = FacetSelection.only(Set.of(A, B)).and(FacetSelection.allExcept(Set.of(B)));
        assertThat(result).isEqualTo(FacetSelection.only(Set.of(A)));
    }

    @Test
    void sameShapeCombinations() {
        assertThat(FacetSelection.only(Set.of(A)).or(FacetSelection.only(Set.of(B))))
                .isEqualTo(FacetSelection.only(Set.of(A, B)));
        assertThat(FacetSelection.only(Set.of(A, B)).and(FacetSelection.only(Set.of(B, C))))
                .isEqualTo(FacetSelection.only(Set.of(B)));
        assertThat(FacetSelection.allExcept(Set.of(A, B)).or(FacetSelection.allExcept(Set.of(B, C))))
                .isEqualTo(FacetSelection.allExcept(Set.of(B)));
        assertThat(FacetSelection.allExcept(Set.of(A)).and(FacetSelection.allExcept(Set.of(B))))
                .isEqualTo(FacetSelection.allExcept(Set.of(A, B)));
        assertThat(FacetSelection.NONE.or(FacetSelection.ALL)).isEqualTo(FacetSelection.ALL);
        assertThat(FacetSelection.NONE.and(FacetSelection.ALL)).isEqualTo(FacetSelection.NONE);
    }
}
