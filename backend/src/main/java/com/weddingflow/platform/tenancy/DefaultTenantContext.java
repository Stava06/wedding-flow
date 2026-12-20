package com.weddingflow.platform.tenancy;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;

/**
 * {@link TenantContext} implementation (LLD §8.2). Values live in thread-locals; the transaction
 * begin hook ({@link TenantAwareJpaDialect}) applies them to every new transaction, and a bind
 * inside an already open transaction runs {@code set_config(…, true)} immediately on the
 * transaction's connection. The first bind in a transaction registers one {@code afterCompletion}
 * callback that restores the thread-local values captured at that bind.
 */
@Component
class DefaultTenantContext implements TenantContext {

    private static final Object RESTORE_KEY = new Object();

    private final JdbcClient jdbc;
    private final ObjectProvider<EntityManagerFactory> entityManagerFactory;

    DefaultTenantContext(JdbcClient jdbc, ObjectProvider<EntityManagerFactory> entityManagerFactory) {
        this.jdbc = jdbc;
        this.entityManagerFactory = entityManagerFactory;
    }

    @Override
    public Optional<UserId> user() {
        return TenantHolder.user().map(UserId::new);
    }

    @Override
    public Optional<WeddingId> wedding() {
        return TenantHolder.wedding().map(WeddingId::new);
    }

    @Override
    public void bindUser(UserId user) {
        Objects.requireNonNull(user, "user");
        registerRestoreOnFirstBind();
        TenantHolder.setUser(user.value());
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            jdbc.sql(TenantSql.BIND_USER).param(user.value().toString()).query(String.class).single();
        }
    }

    @Override
    public void bindWedding(WeddingId wedding) {
        Objects.requireNonNull(wedding, "wedding");
        boolean inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        Optional<UUID> previous = TenantHolder.wedding();
        if (inTransaction && previous.isPresent() && !previous.get().equals(wedding.value())) {
            // Pending JPA writes of the previous wedding must be flushed under its context.
            flushCurrentEntityManager();
        }
        registerRestoreOnFirstBind();
        TenantHolder.setWedding(wedding.value());
        if (inTransaction) {
            jdbc.sql(TenantSql.BIND_WEDDING).param(wedding.value().toString()).query(String.class).single();
        }
    }

    /**
     * Outside a transaction (jobs) the work opens its own transaction and the begin hook applies
     * the value. Inside an open transaction ({@code @ApplicationModuleListener} bodies, whose
     * {@code REQUIRES_NEW} transaction the proxy opened before the method could bind) the value is
     * pushed with {@code set_config(…, true)} at once, as {@link #bindWedding} does, and the
     * previous setting is pushed back after the work, so the rest of the transaction runs under
     * the context it had before (slice 7.6: without this the listener saw no rows under RLS).
     * Callers inside a transaction must return ids or DTOs, never managed entities: a lazy load
     * after the restore runs under the previous wedding and sees 0 rows (see {@link TenantContext}).
     */
    @Override
    public <T> T callAs(WeddingId wedding, Supplier<T> work) {
        Objects.requireNonNull(wedding, "wedding");
        Optional<UUID> previous = TenantHolder.wedding();
        boolean inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        boolean switching = inTransaction && !previous.equals(Optional.of(wedding.value()));
        if (switching && previous.isPresent()) {
            flushCurrentEntityManager();
        }
        TenantHolder.setWedding(wedding.value());
        if (switching) {
            applyWedding(Optional.of(wedding.value()));
        }
        T result;
        try {
            result = work.get();
            if (switching) {
                // Pending JPA writes of this wedding must be flushed under its context.
                flushCurrentEntityManager();
            }
        } catch (RuntimeException | Error failure) {
            restoreAfterFailure(previous, switching, failure);
            throw failure;
        }
        restore(previous, switching);
        return result;
    }

    private void restore(Optional<UUID> previous, boolean switching) {
        TenantHolder.setWedding(previous.orElse(null));
        if (switching && TransactionSynchronizationManager.isActualTransactionActive()) {
            applyWedding(previous);
        }
    }

    /**
     * After a failed piece of work the database transaction may be aborted (SQLSTATE 25P02), so the
     * restoring {@code set_config} can fail too. That failure must not replace the original
     * exception: it is attached as suppressed. The transaction rolls back anyway, and the
     * transaction-local setting dies with it.
     */
    private void restoreAfterFailure(Optional<UUID> previous, boolean switching, Throwable failure) {
        try {
            restore(previous, switching);
        } catch (RuntimeException restoreFailure) {
            failure.addSuppressed(restoreFailure);
        }
    }

    private void applyWedding(Optional<UUID> wedding) {
        jdbc.sql(TenantSql.BIND_WEDDING).param(TenantSql.text(wedding)).query(String.class).single();
    }

    @Override
    public void clear() {
        TenantHolder.setUser(null);
        TenantHolder.setWedding(null);
    }

    private void registerRestoreOnFirstBind() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(RESTORE_KEY)) {
            return;
        }
        UUID user = TenantHolder.user().orElse(null);
        UUID wedding = TenantHolder.wedding().orElse(null);
        TransactionSynchronizationManager.bindResource(RESTORE_KEY, Boolean.TRUE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                TransactionSynchronizationManager.unbindResourceIfPossible(RESTORE_KEY);
                TenantHolder.setUser(user);
                TenantHolder.setWedding(wedding);
            }
        });
    }

    private void flushCurrentEntityManager() {
        EntityManagerFactory factory = entityManagerFactory.getIfAvailable();
        if (factory != null) {
            EntityManager entityManager = EntityManagerFactoryUtils.getTransactionalEntityManager(factory);
            if (entityManager != null) {
                entityManager.flush();
            }
        }
    }
}
