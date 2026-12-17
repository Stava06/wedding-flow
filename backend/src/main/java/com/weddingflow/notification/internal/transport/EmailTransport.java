package com.weddingflow.notification.internal.transport;

/**
 * Provider abstraction (NTF-1, LLD §3.6): SMTP for Mailpit locally, a provider HTTP adapter for
 * the hosted demo later (Q-08). Called by the worker outside any database transaction.
 *
 * <p>Implementations must never log the recipient, subject or body, and must not throw for a
 * delivery failure: they classify it as transient (retried with backoff) or permanent.
 */
public interface EmailTransport {

    SendResult send(OutgoingEmail email);
}
