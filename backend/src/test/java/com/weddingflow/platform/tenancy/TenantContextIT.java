package com.weddingflow.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;

/**
 * The RLS context hook (LLD §8, spike S1; TENANCY §6, T8): values bound before a transaction are
 * applied at its begin; a bind inside an open transaction applies at once; nothing outlives the
 * transaction on the pooled connection or the thread.
 */
class TenantContextIT extends AbstractPostgresIT {

    @Autowired
    TenantContext tenantContext;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void clear() {
        tenantContext.clear();
    }

    @Test
    void contextBoundBeforeTheTransactionIsAppliedAtBegin() {
        UUID user = UUID.randomUUID();
        UUID wedding = UUID.randomUUID();
        tenantContext.bindUser(new UserId(user));
        tenantContext.bindWedding(new WeddingId(wedding));

        assertThat(inTx(status -> settings())).isEqualTo(user + "|" + wedding);
    }

    @Test
    void bindingInsideAnOpenTransactionAppliesImmediatelyAndIsRestoredAfterwards() {
        UUID wedding = UUID.randomUUID();
        String inside = transactions.execute(status -> {
            String before = settings();
            tenantContext.bindWedding(new WeddingId(wedding));
            return before + "/" + settings();
        });
        assertThat(inside).isEqualTo("|/|" + wedding);
        assertThat(tenantContext.wedding()).isEmpty();
    }

    @Test
    void rebindingTwiceRestoresTheValueFromBeforeTheTransaction() {
        UUID original = UUID.randomUUID();
        tenantContext.bindWedding(new WeddingId(original));
        transactions.executeWithoutResult(status -> {
            tenantContext.bindWedding(new WeddingId(UUID.randomUUID()));
            tenantContext.bindWedding(new WeddingId(UUID.randomUUID()));
        });
        assertThat(tenantContext.wedding()).contains(new WeddingId(original));
    }

    /** T8 (hook part): after a transaction with context, transactions without it see nothing. */
    @Test
    void noContextLeaksToTheNextTransactionOnThePool() {
        for (int i = 0; i < 20; i++) {
            UUID wedding = UUID.randomUUID();
            tenantContext.bindWedding(new WeddingId(wedding));
            assertThat(inTx(status -> settings())).isEqualTo("|" + wedding);
            tenantContext.clear();
            assertThat(inTx(status -> settings())).isEqualTo("|");
        }
    }

    @Test
    void callAsBindsForTheWorkAndRestores() {
        UUID wedding = UUID.randomUUID();
        String seen = tenantContext.callAs(new WeddingId(wedding), () -> transactions.execute(status -> settings()));
        assertThat(seen).isEqualTo("|" + wedding);
        assertThat(tenantContext.wedding()).isEmpty();
    }

    private String settings() {
        return jdbc.sql("""
                SELECT coalesce(current_setting('app.user_id', true), '') || '|'
                       || coalesce(current_setting('app.wedding_id', true), '')
                """).query(String.class).single();
    }

    private String inTx(org.springframework.transaction.support.TransactionCallback<String> work) {
        return transactions.execute(work);
    }
}
