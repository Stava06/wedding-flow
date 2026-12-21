package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.weddingflow.seating.internal.domain.SeatingTable;

/** D-98: new tables take the smallest numbers not in use, so the chart has no gaps after a deletion is refilled. */
final class TableNumbers {

    private TableNumbers() {
    }

    /** {@code count} free numbers, ascending. The plan cap keeps this far below {@link SeatingTable#NUMBER_MAX}. */
    static List<Integer> free(Collection<Integer> used, int count) {
        Set<Integer> taken = new HashSet<>(used);
        List<Integer> free = new ArrayList<>(count);
        for (int n = SeatingTable.NUMBER_MIN; free.size() < count; n++) {
            if (n > SeatingTable.NUMBER_MAX) {
                throw new IllegalStateException("no free table number");
            }
            if (!taken.contains(n)) {
                free.add(n);
            }
        }
        return free;
    }

    /**
     * D-110, the restore: every requested number that is still free is kept; the others (taken
     * meanwhile) get the smallest free numbers, in request order, so as many tables as possible
     * come back under their old number.
     */
    static List<Integer> keepOrFree(Collection<Integer> used, List<Integer> requested) {
        Set<Integer> taken = new HashSet<>(used);
        List<Integer> out = new ArrayList<>(requested.size());
        for (int number : requested) {
            out.add(taken.add(number) ? number : null);
        }
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i) == null) {
                int assigned = free(taken, 1).getFirst();
                taken.add(assigned);
                out.set(i, assigned);
            }
        }
        return out;
    }
}
