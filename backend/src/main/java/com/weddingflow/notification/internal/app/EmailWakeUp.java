package com.weddingflow.notification.internal.app;

import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * HLD §10: "a wake-up after commit when something is enqueued", so a new email doesn't wait for
 * the next 5-second poll. Registered once per transaction; runs the dispatcher on a virtual
 * thread after commit (never on rollback). Concurrent wake-ups coalesce into one run, and the
 * dispatcher itself runs one pass at a time per instance. Off when {@code weddingflow.scheduling.enabled}
 * is false (the platform switch for every job; tests drive the worker themselves).
 */
@Component
class EmailWakeUp {

    private static final Logger log = LoggerFactory.getLogger(EmailWakeUp.class);
    private static final Object REGISTERED_KEY = new Object();

    private final ObjectProvider<EmailDispatcher> dispatcher;
    private final boolean enabled;
    private final AtomicBoolean pending = new AtomicBoolean();

    EmailWakeUp(ObjectProvider<EmailDispatcher> dispatcher,
                @Value("${weddingflow.scheduling.enabled:true}") boolean enabled) {
        this.dispatcher = dispatcher;
        this.enabled = enabled;
    }

    void afterCommit() {
        if (!enabled || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(REGISTERED_KEY)) {
            return;
        }
        TransactionSynchronizationManager.bindResource(REGISTERED_KEY, Boolean.TRUE);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                TransactionSynchronizationManager.unbindResourceIfPossible(REGISTERED_KEY);
                if (status == STATUS_COMMITTED) {
                    signal();
                }
            }
        });
    }

    private void signal() {
        if (!pending.compareAndSet(false, true)) {
            return;
        }
        Thread.ofVirtual().name("email-wake-up").start(() -> {
            pending.set(false);
            try {
                dispatcher.getObject().dispatchDue();
            } catch (RuntimeException e) {
                log.warn("email wake-up run failed: {}", e.getClass().getSimpleName());
            }
        });
    }
}
