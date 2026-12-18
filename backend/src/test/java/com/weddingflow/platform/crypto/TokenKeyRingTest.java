package com.weddingflow.platform.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@code WF_TOKEN_KEYS = kid:base64[,…]}, first entry active (HLD §9.1, OPERATIONS §2). */
class TokenKeyRingTest {

    static final String KEY_A = Base64.getEncoder().encodeToString(new byte[32]);
    static final String KEY_B = Base64.getEncoder().encodeToString(filled(32, (byte) 7));

    @Test
    void theFirstKeyIsActiveAndEveryKeyIsFoundById() {
        TokenKeyRing ring = TokenKeyRing.parse("new:" + KEY_B + " , old:" + KEY_A);
        assertThat(ring.active().id()).isEqualTo("new");
        assertThat(ring.byId("old")).isPresent();
        assertThat(ring.byId("nope")).isEmpty();
        assertThat(ring.byId(null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "nokid", ":abc", "bad kid:abc", "k:not base64!", "k:AAAA"})
    void malformedSpecsFailFast(String spec) {
        assertThatThrownBy(() -> TokenKeyRing.parse(spec)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void duplicateIdsAndOverlongIdsFail() {
        assertThatThrownBy(() -> TokenKeyRing.parse("k:" + KEY_A + ",k:" + KEY_B))
                .hasMessageContaining("duplicate");
        assertThatThrownBy(() -> TokenKeyRing.parse("k".repeat(33) + ":" + KEY_A))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void neitherErrorsNorToStringEchoKeyMaterial() {
        String secret = Base64.getEncoder().encodeToString(filled(31, (byte) 9));
        assertThatThrownBy(() -> TokenKeyRing.parse("k:" + secret)).message().doesNotContain(secret);
        TokenKeyRing ring = TokenKeyRing.parse("k:" + KEY_B);
        assertThat(ring.toString()).doesNotContain(KEY_B).contains("k");
        assertThat(ring.active().toString()).isEqualTo("Key[k]");
    }

    static byte[] filled(int length, byte value) {
        byte[] bytes = new byte[length];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }
}
