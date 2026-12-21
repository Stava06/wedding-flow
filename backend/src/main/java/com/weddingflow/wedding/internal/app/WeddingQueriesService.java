package com.weddingflow.wedding.internal.app;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingQueries;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/** {@link WeddingQueries} (LLD §3.2): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class WeddingQueriesService implements WeddingQueries {

    private final WeddingSql sql;

    WeddingQueriesService(WeddingSql sql) {
        this.sql = sql;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<PublicWeddingDetails> publicDetails(WeddingId wedding) {
        return sql.publicDetails(wedding.value());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<String> guestReplyTo(WeddingId wedding) {
        return sql.contactEmail(wedding.value());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<MealOptionRef> mealOptions(WeddingId wedding) {
        return sql.mealOptionRefs(wedding.value());
    }
}
