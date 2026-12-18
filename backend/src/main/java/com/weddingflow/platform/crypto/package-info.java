/**
 * Token cryptography shared by {@code wedding} (co-owner invites) and {@code invitation} (guest
 * links): 32 random bytes, base64url, SHA-256 for lookup, AES-256-GCM with a row-bound AAD for the
 * copyable link (D-14, HLD §9.1, DATABASE_DESIGN §4.4). Exposed as the named interface
 * {@code platform::crypto} (LLD §11.1).
 */
@NamedInterface("crypto")
package com.weddingflow.platform.crypto;

import org.springframework.modulith.NamedInterface;
