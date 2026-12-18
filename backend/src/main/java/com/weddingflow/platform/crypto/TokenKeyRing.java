package com.weddingflow.platform.crypto;

import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/**
 * The AES-256 token keys (HLD §9.1, OPERATIONS §2, THREAT_MODEL A5), parsed from
 * {@code WF_TOKEN_KEYS = kid:base64key[,kid:base64key…]}. The <b>first</b> entry is the active
 * key for new tokens; every listed key can still decrypt, so a key is rotated by putting a new
 * one first and keeping the old ones until a re-encryption has run (an operations runbook item).
 * Key ids are 1–32 characters {@code [A-Za-z0-9._-]} (the {@code token_kid} column CHECK).
 */
public final class TokenKeyRing {

    private static final Pattern KID = Pattern.compile("[A-Za-z0-9._-]{1,32}");

    private final Key active;
    private final Map<String, Key> byId;

    private TokenKeyRing(Map<String, Key> keys) {
        this.byId = Map.copyOf(keys);
        this.active = keys.values().iterator().next();
    }

    /** Fails fast, without echoing key material, on anything malformed. */
    public static TokenKeyRing parse(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("WF_TOKEN_KEYS is empty");
        }
        Map<String, Key> keys = new LinkedHashMap<>();
        for (String entry : spec.split(",")) {
            int colon = entry.indexOf(':');
            String kid = colon < 0 ? "" : entry.substring(0, colon).strip();
            if (!KID.matcher(kid).matches()) {
                throw new IllegalArgumentException("WF_TOKEN_KEYS: every entry is kid:base64, kid 1-32 [A-Za-z0-9._-]");
            }
            byte[] secret;
            try {
                secret = Base64.getDecoder().decode(entry.substring(colon + 1).strip());
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("WF_TOKEN_KEYS: key '" + kid + "' is not base64");
            }
            if (secret.length != 32) {
                throw new IllegalArgumentException("WF_TOKEN_KEYS: key '" + kid + "' must be 32 bytes (AES-256)");
            }
            if (keys.putIfAbsent(kid, new Key(kid, new SecretKeySpec(secret, "AES"))) != null) {
                throw new IllegalArgumentException("WF_TOKEN_KEYS: duplicate key id '" + kid + "'");
            }
        }
        return new TokenKeyRing(keys);
    }

    Key active() {
        return active;
    }

    Optional<Key> byId(String kid) {
        return Optional.ofNullable(kid == null ? null : byId.get(kid));
    }

    /** Every key, active or decrypt-only (for {@link ThrowawayKeyGuard}). */
    Collection<Key> keys() {
        return byId.values();
    }

    @Override
    public String toString() {
        return "TokenKeyRing[active=" + active.id() + ", keys=" + byId.keySet() + "]";
    }

    record Key(String id, SecretKey secret) {

        @Override
        public String toString() {
            return "Key[" + id + "]";
        }
    }
}
