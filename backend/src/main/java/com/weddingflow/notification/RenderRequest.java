package com.weddingflow.notification;

import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

import com.weddingflow.shared.WeddingId;

/** What the worker asks an {@link EmailContentProvider} to render (LLD §3.6). */
public record RenderRequest(WeddingId weddingId, EmailKind kind, UUID contentRef,
                            OptionalLong contentVersion, Locale locale) {
}
