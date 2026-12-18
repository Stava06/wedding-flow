package com.weddingflow.guest.internal.app;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/** {@link GuestQueries} (LLD §3.3): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class GuestQueriesService implements GuestQueries {

    private final GuestSql sql;

    GuestQueriesService(GuestSql sql) {
        this.sql = sql;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<GuestExportRow> exportRows(WeddingId wedding) {
        return sql.exportRows(wedding.value()).stream()
                .map(r -> new GuestExportRow(GuestId.of(r.guestId()), HouseholdId.of(r.householdId()), r.household(),
                        r.firstName(), Optional.ofNullable(r.lastName()), r.ageGroup(), r.needsSeat(),
                        Optional.ofNullable(r.email()), Optional.ofNullable(r.phone()), r.tags(),
                        Optional.ofNullable(r.householdEmail()), Optional.ofNullable(r.householdPhone()),
                        r.plusOneAllowance(), Optional.ofNullable(r.notes()), r.origin()))
                .toList();
    }
}
