package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.WeddingStatus;

/** LLD §5.1, WED-3, D-23: the only legal transitions; no way back. */
class WeddingStatusTransitionsTest {

    @Test
    void exactlyTheDocumentedTransitionsAreAllowed() {
        Set<String> allowed = new HashSet<>();
        for (WeddingStatus from : WeddingStatus.values()) {
            for (WeddingStatus to : WeddingStatus.values()) {
                if (WeddingStatusTransitions.isAllowed(from, to)) {
                    allowed.add(from + "->" + to);
                }
            }
        }
        assertThat(allowed).containsExactlyInAnyOrder("PLANNING->COMPLETED", "PLANNING->CANCELLED",
                "COMPLETED->ARCHIVED");
    }

    @Test
    void readOnlyStatusesAreArchivedAndCancelled() {
        assertThat(WeddingStatus.ARCHIVED.isReadOnly()).isTrue();
        assertThat(WeddingStatus.CANCELLED.isReadOnly()).isTrue();
        assertThat(WeddingStatus.PLANNING.isReadOnly()).isFalse();
        assertThat(WeddingStatus.COMPLETED.isReadOnly()).isFalse();
    }
}
