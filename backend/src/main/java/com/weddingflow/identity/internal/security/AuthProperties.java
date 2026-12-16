package com.weddingflow.identity.internal.security;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * {@code weddingflow.auth.*}: the Keycloak client of the BFF (ADR-004 §1, LLD §9).
 *
 * @param issuerUri the realm issuer, e.g. {@code http://localhost:8180/realms/weddingflow}
 * @param clientId confidential client id ({@code weddingflow-bff})
 * @param clientSecret client secret, from the environment only
 * @param absoluteSessionLifetime D-24: 7 days, enforced by {@code AbsoluteSessionLifetimeFilter}
 */
@Validated
@ConfigurationProperties("weddingflow.auth")
public record AuthProperties(@NotNull URI issuerUri, @NotBlank String clientId, @NotBlank String clientSecret,
                             @NotNull Duration absoluteSessionLifetime) {
}
