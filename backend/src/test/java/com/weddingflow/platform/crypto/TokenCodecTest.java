package com.weddingflow.platform.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** DATABASE_DESIGN §4.4 / HLD §9.1 token format, hash and row-bound AES-GCM. */
class TokenCodecTest {

    private final TokenCodec codec = new TokenCodec(
            TokenKeyRing.parse("k2:" + TokenKeyRingTest.KEY_B + ",k1:" + TokenKeyRingTest.KEY_A), new SecureRandom());
    private final UUID wedding = UUID.randomUUID();
    private final UUID row = UUID.randomUUID();

    @Test
    void tokensAre43Base64UrlCharactersAndRoundTrip() {
        TokenCodec.RawToken token = codec.newToken();
        String encoded = token.encoded();
        assertThat(encoded).matches("[A-Za-z0-9_-]{43}");
        assertThat(codec.decode(encoded)).contains(token);
        assertThat(codec.newToken()).isNotEqualTo(token);
    }

    @Test
    void decodeRejectsEverythingElse() {
        String valid = codec.newToken().encoded();
        for (String bad : new String[] {null, "", valid.substring(1), valid + "A", valid.replace(valid.charAt(0), '+'),
                valid.substring(0, 42) + "="}) {
            assertThat(codec.decode(bad)).as(String.valueOf(bad)).isEmpty();
        }
    }

    @Test
    void theHashIsSha256OfTheRawBytes() throws Exception {
        TokenCodec.RawToken token = codec.newToken();
        assertThat(codec.hash(token)).hasSize(TokenCodec.HASH_BYTES)
                .isEqualTo(MessageDigest.getInstance("SHA-256").digest(token.bytes()));
    }

    @Test
    void sealUsesTheActiveKeyAndOpensOnlyForTheSameRow() {
        TokenCodec.RawToken token = codec.newToken();
        TokenCodec.Sealed sealed = codec.seal(token, wedding, row);
        assertThat(sealed.keyId()).isEqualTo("k2");
        assertThat(sealed.ciphertext()).hasSize(TokenCodec.CIPHERTEXT_BYTES);
        assertThat(codec.open("k2", sealed.ciphertext(), wedding, row)).contains(token);

        // A ciphertext copied to another row or wedding fails (AAD), and so does a wrong or unknown key.
        assertThat(codec.open("k2", sealed.ciphertext(), wedding, UUID.randomUUID())).isEmpty();
        assertThat(codec.open("k2", sealed.ciphertext(), UUID.randomUUID(), row)).isEmpty();
        assertThat(codec.open("k1", sealed.ciphertext(), wedding, row)).isEmpty();
        assertThat(codec.open("gone", sealed.ciphertext(), wedding, row)).isEmpty();
        assertThat(codec.open("k2", null, wedding, row)).isEmpty();
        assertThat(codec.open("k2", new byte[59], wedding, row)).isEmpty();

        byte[] tampered = sealed.ciphertext().clone();
        tampered[20] ^= 1;
        assertThat(codec.open("k2", tampered, wedding, row)).isEmpty();
    }

    @Test
    void anOlderKeyStillOpensAfterRotation() {
        TokenCodec old = new TokenCodec(TokenKeyRing.parse("k1:" + TokenKeyRingTest.KEY_A), new SecureRandom());
        TokenCodec.RawToken token = old.newToken();
        TokenCodec.Sealed sealed = old.seal(token, wedding, row);
        assertThat(codec.open(sealed.keyId(), sealed.ciphertext(), wedding, row)).contains(token);
    }

    @Test
    void nonceIsFreshSoTheSameTokenSealsDifferently() {
        TokenCodec.RawToken token = codec.newToken();
        assertThat(codec.seal(token, wedding, row).ciphertext()).isNotEqualTo(codec.seal(token, wedding, row).ciphertext());
    }

    @Test
    void toStringNeverShowsTheToken() {
        TokenCodec.RawToken token = codec.newToken();
        assertThat(token.toString()).doesNotContain(token.encoded()).isEqualTo("RawToken[redacted]");
        assertThat(codec.seal(token, wedding, row).toString()).isEqualTo("Sealed[keyId=k2]");
    }
}
