package com.weddingflow.platform.tenancy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** OPERATIONS §7.2: the bound wedding's id follows the tenant holder into the logging MDC. */
class TenantHolderMdcTest {

    @AfterEach
    void clear() {
        TenantHolder.setWedding(null);
        TenantHolder.setUser(null);
    }

    @Test
    void theWeddingIdIsInTheMdcWhileBound() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        TenantHolder.setWedding(first);
        assertThat(MDC.get(TenantHolder.MDC_WEDDING)).isEqualTo(first.toString());
        TenantHolder.setWedding(second);
        assertThat(MDC.get(TenantHolder.MDC_WEDDING)).isEqualTo(second.toString());
        TenantHolder.setWedding(null);
        assertThat(MDC.get(TenantHolder.MDC_WEDDING)).isNull();
    }

    @Test
    void theUserIdIsNeverInTheMdc() {
        TenantHolder.setUser(UUID.randomUUID());

        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    }
}
