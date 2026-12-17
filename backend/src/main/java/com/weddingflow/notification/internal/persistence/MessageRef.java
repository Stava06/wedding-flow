package com.weddingflow.notification.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import com.weddingflow.notification.EmailKind;

/** The ids an outcome event carries, returned by the worker's guarded status updates. */
public record MessageRef(EmailKind kind, UUID contentRef, Optional<UUID> requestRef) {
}
