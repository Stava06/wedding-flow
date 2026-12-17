package com.weddingflow.shared;

import java.time.Clock;
import java.util.UUID;

/**
 * Application-generated primary keys: UUIDv7 (DATABASE_DESIGN §1, LLD §1.3, D-50). Ids are
 * created in Java before the insert, so they can be bound as tenant context or used as AAD first.
 */
public final class Ids {

    private static final UuidV7Generator GENERATOR = new UuidV7Generator(Clock.systemUTC());

    private Ids() {
    }

    public static UUID newId() {
        return GENERATOR.next();
    }
}
