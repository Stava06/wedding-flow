package com.weddingflow.platform.crypto;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Set;

/**
 * Refuses the throwaway development token key that the repository's {@code .env.example} commits
 * (PR #31 review): a {@code .env} copied unchanged onto a server would otherwise encrypt real
 * invite tokens with a key anyone can read on GitHub. The key is allowed only when every active
 * profile is {@code local} or {@code test} (owner decision on PR #37: "Only local/test"); with no
 * active profile, or any other profile alongside them (for example {@code demo,local}), start-up
 * is refused. Every listed key is checked, decrypt-only ones
 * too, and only by a SHA-256 fingerprint of its bytes, so the key itself appears neither here nor
 * in the error message.
 */
final class ThrowawayKeyGuard {

    /** SHA-256 of the 32 key bytes of {@code WF_TOKEN_KEYS} in {@code .env.example}. */
    static final String EXAMPLE_KEY_SHA256 = "258f2fbf6da7ece9d851a1b923b53176b2db3a94208aff858f26b72163cd4634";

    static final Set<String> PROFILES_ALLOWING_IT = Set.of("local", "test");

    private ThrowawayKeyGuard() {
    }

    /** Throws {@link IllegalStateException}, naming only the key id, if the example key is listed. */
    static void check(TokenKeyRing ring, Collection<String> activeProfiles) {
        if (!activeProfiles.isEmpty() && PROFILES_ALLOWING_IT.containsAll(activeProfiles)) {
            return;
        }
        byte[] example = HexFormat.of().parseHex(EXAMPLE_KEY_SHA256);
        for (TokenKeyRing.Key key : ring.keys()) {
            if (MessageDigest.isEqual(example, sha256(key.secret().getEncoded()))) {
                throw new IllegalStateException("WF_TOKEN_KEYS: key '" + key.id() + "' is the throwaway"
                        + " development key from .env.example, which is allowed only when every active profile"
                        + " is local or test. Generate a key with `openssl rand -base64 32`.");
            }
        }
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // every JDK has SHA-256
        }
    }
}
