package com.weddingflow.wedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.modulith.test.ApplicationModuleTest.BootstrapMode;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.RuntimeRoleGuard;
import com.weddingflow.support.TestBeans;

/**
 * The wedding module bootstrapped with its direct dependencies only (LLD §11.3,
 * {@code @ApplicationModuleTest} DIRECT_DEPENDENCIES: identity, notification, audit and the shared
 * modules): it starts without the rest of the application, exposes its guard, and plugs its
 * {@code MEMBER_INVITE} renderer into notification's SPI.
 */
@ApplicationModuleTest(mode = BootstrapMode.DIRECT_DEPENDENCIES)
@ActiveProfiles("test")
@Import({RuntimeRoleGuard.class, TestBeans.class})
class WeddingModuleIT {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        AbstractPostgresIT.register(registry);
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    WeddingAccess access;

    @Autowired
    List<EmailContentProvider> providers;

    @Test
    void theModuleStartsWithItsDirectDependencies() {
        assertThat(context.getBeanNamesForType(WeddingAccess.class)).hasSize(1);
    }

    @Test
    void theMemberInviteRendererIsTheOnlyProviderForItsKind() {
        assertThat(providers.stream().filter(p -> p.kinds().contains(EmailKind.MEMBER_INVITE))).hasSize(1);
    }

    /** LLD §7.1: the guard joins the caller's transaction and refuses to run without one. */
    @Test
    void theGuardNeedsATransaction() {
        assertThatThrownBy(() -> access.require(WeddingId.of(UUID.randomUUID()), WeddingRole.VIEWER, AccessIntent.READ))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
