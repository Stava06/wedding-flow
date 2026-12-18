package com.weddingflow.platform.crypto;

import java.security.SecureRandom;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The {@link TokenCodec} bean, keyed from {@code weddingflow.tokens.keys} ({@code WF_TOKEN_KEYS}).
 * Start-up fails on a malformed key list and, unless every active profile is {@code local} or
 * {@code test}, on the throwaway key of {@code .env.example} ({@link ThrowawayKeyGuard}).
 */
@Configuration(proxyBeanMethods = false)
class CryptoConfiguration {

    @Bean
    TokenCodec tokenCodec(@Value("${weddingflow.tokens.keys}") String keys, Environment environment) {
        TokenKeyRing ring = TokenKeyRing.parse(keys);
        ThrowawayKeyGuard.check(ring, List.of(environment.getActiveProfiles()));
        return new TokenCodec(ring, new SecureRandom());
    }
}
