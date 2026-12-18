package com.weddingflow.platform.crypto;

import java.security.SecureRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The {@link TokenCodec} bean, keyed from {@code weddingflow.tokens.keys} ({@code WF_TOKEN_KEYS}). */
@Configuration(proxyBeanMethods = false)
class CryptoConfiguration {

    @Bean
    TokenCodec tokenCodec(@Value("${weddingflow.tokens.keys}") String keys) {
        return new TokenCodec(TokenKeyRing.parse(keys), new SecureRandom());
    }
}
