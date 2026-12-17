package com.weddingflow.notification.internal.app;

import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import com.weddingflow.notification.internal.transport.EmailTransport;
import com.weddingflow.notification.internal.transport.OutgoingEmail;
import com.weddingflow.notification.internal.transport.SendResult;

/**
 * Test transport: records every email it was given and answers with the queued results, or
 * {@code Accepted} when none is queued. Thread-safe (concurrent-worker test).
 */
public final class RecordingTransport implements EmailTransport {

    private final List<OutgoingEmail> sent = new CopyOnWriteArrayList<>();
    private final Queue<SendResult> results = new ConcurrentLinkedQueue<>();
    private volatile Function<OutgoingEmail, SendResult> beforeAnswer = email -> null;

    @Override
    public SendResult send(OutgoingEmail email) {
        sent.add(email);
        SendResult override = beforeAnswer.apply(email);
        if (override != null) {
            return override;
        }
        SendResult next = results.poll();
        return next != null ? next : new SendResult.Accepted("provider-" + UUID.randomUUID());
    }

    public RecordingTransport thenAnswer(SendResult... answers) {
        results.addAll(List.of(answers));
        return this;
    }

    /** Runs before answering, e.g. to simulate a slow provider or a concurrent change. */
    public RecordingTransport onSend(Function<OutgoingEmail, SendResult> hook) {
        this.beforeAnswer = hook;
        return this;
    }

    public List<OutgoingEmail> sent() {
        return List.copyOf(sent);
    }

    public void reset() {
        sent.clear();
        results.clear();
        beforeAnswer = email -> null;
    }
}
