package com.weddingflow.notification;

import java.util.Set;

/**
 * SPI implemented by the module that owns an email's content (HLD §5.1 dependency inversion 2,
 * §6.3): {@code wedding} for {@link EmailKind#MEMBER_INVITE}, {@code invitation} for
 * {@link EmailKind#INVITATION} and {@link EmailKind#RSVP_CONFIRMATION}. Exactly one provider per
 * kind; the worker fails to start otherwise.
 *
 * <p>Called by the worker at send time, in a transaction bound to the message's wedding. The
 * provider re-validates its source (revoked, regenerated, read-only wedding, …) and returns
 * {@link RenderOutcome.Cancel} when the email must not go out. It decrypts any token only in
 * memory; the rendered result is never persisted or logged. Every user-supplied value must be
 * HTML-escaped in {@code html}: no user HTML ever reaches an email.
 */
public interface EmailContentProvider {

    Set<EmailKind> kinds();

    RenderOutcome render(RenderRequest request);
}
