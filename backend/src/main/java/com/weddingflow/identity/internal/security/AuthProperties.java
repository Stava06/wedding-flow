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
 * @param issuerUri the realm issuer, e.g. {@code http://localhost:8180/realms/weddingflow}: the
 *        expected {@code iss} of every token, and the base of the endpoints the browser visits
 *        (authorization, end session)
 * @param backchannelUri base of the endpoints the app itself calls (token, JWKS); the issuer by
 *        default. Differs from it only where the app reaches Keycloak by another address than the
 *        browser, as in the local Compose stack ({@code http://keycloak:8180/realms/weddingflow}),
 *        where Keycloak keeps the issuer fixed ({@code KC_HOSTNAME}, backchannel dynamic)
 * @param clientId confidential client id ({@code weddingflow-bff}; the Compose stack uses its own)
 * @param clientSecret client secret, from the environment only
 * @param absoluteSessionLifetime D-24: 7 days, enforced by {@code AbsoluteSessionLifetimeFilter}
 */
@Validated
@ConfigurationProperties("weddingflow.auth")
public record AuthProperties(@NotNull URI issuerUri, @NotNull URI backchannelUri, @NotBlank String clientId,
                             @NotBlank String clientSecret,
                             @NotNull Duration absoluteSessionLifetime) {
}
