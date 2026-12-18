package com.weddingflow.platform.crypto;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Token encoding of DATABASE_DESIGN §4.4 and HLD §9.1, for invitation and co-owner invite tokens:
 * <ul>
 *   <li>a token is 32 random bytes, shown to people as 43 base64url characters without padding;</li>
 *   <li>{@code token_hash = SHA-256(raw)} (32 bytes) is the lookup key;</li>
 *   <li>{@code token_ciphertext = nonce (12) ‖ AES-256-GCM(key[kid], nonce, raw, AAD) ‖ tag (16)}
 *       = 60 bytes, with {@code AAD = wedding_id ‖ row_id} (two 16-byte UUIDs), so a ciphertext
 *       copied to another row fails to decrypt;</li>
 *   <li>{@code token_kid} names the key; keys come from {@link TokenKeyRing} ({@code WF_TOKEN_KEYS}),
 *       never from the database or the repository (D-14).</li>
 * </ul>
 * Nothing here logs or prints a token, a key or a plaintext.
 */
public final class TokenCodec {

    public static final int TOKEN_BYTES = 32;
    public static final int HASH_BYTES = 32;
    public static final int CIPHERTEXT_BYTES = 60;

    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final Pattern ENCODED = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final TokenKeyRing keys;
    private final SecureRandom random;

    public TokenCodec(TokenKeyRing keys, SecureRandom random) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.random = Objects.requireNonNull(random, "random");
    }

    /** A new random token. */
    public RawToken newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return new RawToken(bytes);
    }

    /** Parses the 43-character base64url form; empty for anything else (no DB lookup needed then). */
    public Optional<RawToken> decode(String encoded) {
        if (encoded == null || !ENCODED.matcher(encoded).matches()) {
            return Optional.empty();
        }
        byte[] bytes = Base64.getUrlDecoder().decode(encoded);
        return bytes.length == TOKEN_BYTES ? Optional.of(new RawToken(bytes)) : Optional.empty();
    }

    public byte[] hash(RawToken token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.bytes());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** Encrypts with the active key; the AAD binds the ciphertext to its row. */
    public Sealed seal(RawToken token, UUID weddingId, UUID rowId) {
        TokenKeyRing.Key key = keys.active();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key.secret(), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(weddingId, rowId));
            byte[] encrypted = cipher.doFinal(token.bytes());
            byte[] out = ByteBuffer.allocate(CIPHERTEXT_BYTES).put(nonce).put(encrypted).array();
            return new Sealed(key.id(), out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("token encryption failed", e);
        }
    }

    /**
     * Decrypts a stored ciphertext. Empty when the key id is unknown or the ciphertext doesn't
     * belong to this row (wrong AAD, tampering): the caller treats the link as unusable.
     */
    public Optional<RawToken> open(String keyId, byte[] ciphertext, UUID weddingId, UUID rowId) {
        Optional<TokenKeyRing.Key> key = keys.byId(keyId);
        if (key.isEmpty() || ciphertext == null || ciphertext.length != CIPHERTEXT_BYTES) {
            return Optional.empty();
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key.get().secret(),
                    new GCMParameterSpec(TAG_BITS, ciphertext, 0, NONCE_BYTES));
            cipher.updateAAD(aad(weddingId, rowId));
            byte[] plain = cipher.doFinal(ciphertext, NONCE_BYTES, ciphertext.length - NONCE_BYTES);
            return plain.length == TOKEN_BYTES ? Optional.of(new RawToken(plain)) : Optional.empty();
        } catch (AEADBadTagException e) {
            return Optional.empty();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("token decryption failed", e);
        }
    }

    static byte[] aad(UUID weddingId, UUID rowId) {
        return ByteBuffer.allocate(32)
                .putLong(weddingId.getMostSignificantBits()).putLong(weddingId.getLeastSignificantBits())
                .putLong(rowId.getMostSignificantBits()).putLong(rowId.getLeastSignificantBits())
                .array();
    }

    /** A plaintext token; {@code toString} never shows it (LLD §11.2 R14). */
    public static final class RawToken {

        private final byte[] bytes;

        RawToken(byte[] bytes) {
            if (bytes.length != TOKEN_BYTES) {
                throw new IllegalArgumentException("a token has " + TOKEN_BYTES + " bytes");
            }
            this.bytes = bytes.clone();
        }

        byte[] bytes() {
            return bytes.clone();
        }

        /** The 43-character base64url form, for a link rendered in memory only. */
        public String encoded() {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof RawToken that && MessageDigest.isEqual(bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "RawToken[redacted]";
        }
    }

    /** What is stored: the key id and the 60-byte ciphertext. */
    public record Sealed(String keyId, byte[] ciphertext) {

        @Override
        public String toString() {
            return "Sealed[keyId=" + keyId + "]";
        }
    }
}
