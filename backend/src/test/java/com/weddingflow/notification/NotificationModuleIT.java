package com.weddingflow.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.modulith.test.AssertablePublishedEvents;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.weddingflow.notification.internal.app.EmailDispatcher;
import com.weddingflow.notification.internal.app.RecordingTransport;
import com.weddingflow.notification.internal.app.StubContentProvider;
import com.weddingflow.notification.internal.transport.SendResult;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.RuntimeRoleGuard;
import com.weddingflow.support.TestBeans;

/**
 * The notification module bootstrapped alone (LLD §11.3, {@code @ApplicationModuleTest}
 * STANDALONE: notification plus the shared modules), driven through its public API only:
 * {@link OutboundEmails} in the caller's transaction, an {@link EmailContentProvider} bean as the
 * SPI, and the events it publishes. The transport is a test bean.
 */
@ApplicationModuleTest
@ActiveProfiles("test")
@Import({RuntimeRoleGuard.class, TestBeans.class, NotificationModuleIT.Beans.class})
class NotificationModuleIT {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        AbstractPostgresIT.register(registry);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Beans {

        @Bean
        RecordingTransport recordingTransport() {
            return new RecordingTransport();
        }

        @Bean
        StubContentProvider stubContentProvider(TenantContext tenantContext) {
            return new StubContentProvider(tenantContext);
        }
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    OutboundEmails outboundEmails;

    @Autowired
    EmailDispatcher dispatcher;

    @Autowired
    RecordingTransport transport;

    @Autowired
    StubContentProvider provider;

    @Autowired
    TenantContext tenantContext;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void emptyQueue() throws SQLException {
        try (Connection su = PostgresTestContainer.connectAsSuperuser()) {
            su.createStatement().execute("DELETE FROM notification.email_message");
        }
        transport.reset();
        provider.reset();
    }

    @Test
    void bootsWithoutAnyBusinessModule() {
        assertThat(context.getBeanNamesForType(OutboundEmails.class)).hasSize(1);
        assertThat(context.getBeanDefinitionNames())
                .noneMatch(name -> context.getType(name) != null
                        && context.getType(name).getPackageName().matches(
                                "com\\.weddingflow\\.(identity|wedding|guest|invitation|seating|audit|dashboard)(\\..*)?"));
    }

    @Test
    void aQueuedEmailIsSentAndEmailDispatchedIsPublished(AssertablePublishedEvents events) {
        WeddingId wedding = WeddingId.of(UUID.randomUUID());
        UUID invite = UUID.randomUUID();
        UUID request = UUID.randomUUID();

        EnqueueResult result = inWedding(wedding, () -> outboundEmails.enqueue(new EmailRequest.Keyed(
                wedding, EmailKind.MEMBER_INVITE, invite, "co-owner@example.test", Locale.ENGLISH,
                "invite:" + invite, OptionalLong.empty(), Optional.of(request))));
        assertThat(result).isEqualTo(EnqueueResult.ENQUEUED);

        assertThat(dispatcher.dispatchDue()).isEqualTo(1);

        assertThat(transport.sent()).singleElement()
                .satisfies(email -> assertThat(email.to()).isEqualTo("co-owner@example.test"));
        assertThat(provider.boundWeddings()).containsExactly(Optional.of(wedding));
        events.assertThat()
                .contains(EmailDispatched.class)
                .matching(EmailDispatched::contentRef, invite::equals)
                .matching(EmailDispatched::requestRef, (Optional.of(request))::equals)
                .matching(EmailDispatched::weddingId, wedding::equals);
    }

    @Test
    void aTransientFailurePublishesANonPermanentEmailFailed(AssertablePublishedEvents events) {
        WeddingId wedding = WeddingId.of(UUID.randomUUID());
        UUID household = UUID.randomUUID();
        inWedding(wedding, () -> outboundEmails.enqueue(new EmailRequest.Keyed(
                wedding, EmailKind.RSVP_CONFIRMATION, household, "guest@example.test", Locale.of("he"),
                "rsvp:" + household, OptionalLong.empty(), Optional.empty())));
        transport.thenAnswer(SendResult.Failed.transientFailure("SMTP_CONNECT"));

        dispatcher.dispatchDue();

        events.assertThat()
                .contains(EmailFailed.class)
                .matching(EmailFailed::contentRef, household::equals)
                .matching(EmailFailed::permanent, Boolean.FALSE::equals)
                .matching(EmailFailed::reasonCode, Optional.empty()::equals);
    }

    @Test
    void cancelledEmailsAreNotSent() {
        WeddingId wedding = WeddingId.of(UUID.randomUUID());
        UUID invite = UUID.randomUUID();
        inWedding(wedding, () -> outboundEmails.enqueue(new EmailRequest.Keyed(
                wedding, EmailKind.MEMBER_INVITE, invite, "co-owner@example.test", Locale.ENGLISH,
                "invite:" + invite, OptionalLong.empty(), Optional.empty())));

        assertThat(inWedding(wedding, () -> outboundEmails.cancel(wedding, EmailKind.MEMBER_INVITE, invite))).isEqualTo(1);
        assertThat(dispatcher.dispatchDue()).isZero();
        assertThat(transport.sent()).isEmpty();
    }

    private <T> T inWedding(WeddingId wedding, Supplier<T> work) {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        return tenantContext.callAs(wedding, () -> transactions.execute(status -> work.get()));
    }
}
