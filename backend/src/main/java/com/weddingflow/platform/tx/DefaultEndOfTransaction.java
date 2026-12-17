package com.weddingflow.platform.tx;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

/**
 * {@link EndOfTransaction} as one {@link TransactionSynchronization} per transaction (LLD §7.4):
 * {@code beforeCommit} flushes the persistence context, then runs the registered actions in order,
 * rebinding each action's wedding (TenantContext) when it differs from the one currently bound.
 */
@Component
class DefaultEndOfTransaction implements EndOfTransaction {

    private static final Object KEY = new Object();

    private final TenantContext tenant;
    private final ObjectProvider<EntityManagerFactory> entityManagerFactory;

    DefaultEndOfTransaction(TenantContext tenant, ObjectProvider<EntityManagerFactory> entityManagerFactory) {
        this.tenant = tenant;
        this.entityManagerFactory = entityManagerFactory;
    }

    @Override
    public void run(int order, Runnable action) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("EndOfTransaction.run needs an active transaction");
        }
        Phase phase = (Phase) TransactionSynchronizationManager.getResource(KEY);
        if (phase == null) {
            phase = new Phase();
            TransactionSynchronizationManager.bindResource(KEY, phase);
            TransactionSynchronizationManager.registerSynchronization(phase);
        }
        phase.add(order, tenant.wedding(), action);
    }

    private record Entry(int order, int sequence, Optional<WeddingId> wedding, Runnable action) {
    }

    private final class Phase implements TransactionSynchronization {

        private final List<Entry> entries = new ArrayList<>();
        private boolean running;

        void add(int order, Optional<WeddingId> wedding, Runnable action) {
            if (running) {
                throw new IllegalStateException("EndOfTransaction.run called from an end-phase action");
            }
            entries.add(new Entry(order, entries.size(), wedding, action));
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            running = true;
            flushPersistenceContext();
            Optional<WeddingId> start = tenant.wedding();
            entries.sort(Comparator.comparingInt(Entry::order).thenComparingInt(Entry::sequence));
            for (Entry entry : entries) {
                if (entry.wedding().isPresent() && !entry.wedding().equals(tenant.wedding())) {
                    tenant.bindWedding(entry.wedding().get());
                }
                entry.action().run();
            }
            flushPersistenceContext();
            if (start.isPresent() && !start.equals(tenant.wedding())) {
                tenant.bindWedding(start.get());
            }
        }

        @Override
        public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(KEY);
        }

        private void flushPersistenceContext() {
            EntityManagerFactory factory = entityManagerFactory.getIfAvailable();
            if (factory != null) {
                EntityManager entityManager = EntityManagerFactoryUtils.getTransactionalEntityManager(factory);
                if (entityManager != null) {
                    entityManager.flush();
                }
            }
        }
    }
}
