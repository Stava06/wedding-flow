package com.weddingflow.platform.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

/** The start-up guard against {@code .env.example}'s throwaway token key (PR #31 review). */
class ThrowawayKeyGuardTest {

    /** The key as committed in {@code .env.example} (public by design; test code only). */
    static final String EXAMPLE_KEY = exampleKeyFromEnvExample();
    static final String OTHER_KEY = TokenKeyRingTest.KEY_B;

    @Test
    void theFingerprintMatchesTheKeyInEnvExample() {
        byte[] bytes = Base64.getDecoder().decode(EXAMPLE_KEY);
        assertThat(HexFormat.of().formatHex(ThrowawayKeyGuard.sha256(bytes)))
                .isEqualTo(ThrowawayKeyGuard.EXAMPLE_KEY_SHA256);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "default", "prod", "demo", "demo,local", "prod,test", "local,demo,test"})
    void theExampleKeyIsRefusedUnlessEveryProfileIsLocalOrTest(String profiles) {
        TokenKeyRing ring = TokenKeyRing.parse("local-1:" + EXAMPLE_KEY);

        assertThatThrownBy(() -> ThrowawayKeyGuard.check(ring, profiles(profiles)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'local-1'")
                .hasMessageContaining(".env.example")
                .hasMessageNotContaining(EXAMPLE_KEY);
    }

    @Test
    void aDecryptOnlyEntryWithTheExampleKeyIsRefusedToo() {
        TokenKeyRing ring = TokenKeyRing.parse("prod-2:" + OTHER_KEY + ",renamed:" + EXAMPLE_KEY);

        assertThatThrownBy(() -> ThrowawayKeyGuard.check(ring, List.of("prod")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'renamed'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "test", "local,test"})
    void theExampleKeyIsAllowedWhenEveryProfileIsLocalOrTest(String profiles) {
        TokenKeyRing ring = TokenKeyRing.parse("local-1:" + EXAMPLE_KEY);

        assertThatCode(() -> ThrowawayKeyGuard.check(ring, profiles(profiles))).doesNotThrowAnyException();
    }

    @Test
    void anyOtherKeyPassesInEveryProfile() {
        TokenKeyRing ring = TokenKeyRing.parse("prod-1:" + OTHER_KEY + ",prod-0:" + TokenKeyRingTest.KEY_A);

        assertThatCode(() -> ThrowawayKeyGuard.check(ring, List.of())).doesNotThrowAnyException();
    }

    @Test
    void theTokenCodecBeanFailsStartUpWithTheExampleKey() {
        CryptoConfiguration configuration = new CryptoConfiguration();
        MockEnvironment plain = new MockEnvironment();
        MockEnvironment local = new MockEnvironment();
        local.setActiveProfiles("local");
        MockEnvironment demoAndLocal = new MockEnvironment();
        demoAndLocal.setActiveProfiles("demo", "local");

        assertThatThrownBy(() -> configuration.tokenCodec("local-1:" + EXAMPLE_KEY, plain))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(EXAMPLE_KEY);
        assertThatThrownBy(() -> configuration.tokenCodec("local-1:" + EXAMPLE_KEY, demoAndLocal))
                .isInstanceOf(IllegalStateException.class);
        assertThat(configuration.tokenCodec("local-1:" + EXAMPLE_KEY, local)).isNotNull();
        assertThat(configuration.tokenCodec("prod-1:" + OTHER_KEY, plain)).isNotNull();
    }

    private static List<String> profiles(String commaSeparated) {
        return commaSeparated.isEmpty() ? List.of() : List.of(commaSeparated.split(","));
    }

    /** Reads {@code WF_TOKEN_KEYS} from the repository's {@code .env.example} (tests run in {@code backend/}). */
    private static String exampleKeyFromEnvExample() {
        try {
            String line = Files.readAllLines(Path.of("..", ".env.example")).stream()
                    .filter(l -> l.startsWith("WF_TOKEN_KEYS="))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(".env.example has no WF_TOKEN_KEYS"));
            String spec = line.substring("WF_TOKEN_KEYS=".length()).strip();
            return spec.substring(spec.indexOf(':') + 1);
        } catch (IOException e) {
            throw new IllegalStateException("can't read ../.env.example", e);
        }
    }
}
