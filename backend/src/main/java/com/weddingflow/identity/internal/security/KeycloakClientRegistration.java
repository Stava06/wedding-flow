package com.weddingflow.identity.internal.security;

import java.util.Map;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;

/**
 * The single OIDC client registration, {@code keycloak} (ADR-004 §1).
 *
 * <p>Built from the issuer with Keycloak's fixed endpoint paths instead of OIDC discovery, so the
 * application starts while Keycloak is down (ADR-004 risks: existing sessions keep working) and
 * tests can point it at a local fake issuer. Only standard OIDC endpoints are used (D-08).
 * <ul>
 *   <li>authorization code with PKCE S256 ({@code requireProofKey}), confidential client with
 *       {@code client_secret_basic};</li>
 *   <li>no user-info endpoint: the claims come from the validated ID token;</li>
 *   <li>principal name = {@code sub} (LLD §9.1), so Spring Session's principal index holds the
 *       Keycloak subject that back-channel logout looks up;</li>
 *   <li>{@code end_session_endpoint} metadata for RP-initiated logout (IAM-7).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class KeycloakClientRegistration {

    static final String REGISTRATION_ID = "keycloak";

    @Bean
    ClientRegistrationRepository clientRegistrationRepository(AuthProperties properties) {
        return new InMemoryClientRegistrationRepository(registration(properties));
    }

    static ClientRegistration registration(AuthProperties properties) {
        String issuer = properties.issuerUri().toString().replaceAll("/+$", "");
        String endpoints = issuer + "/protocol/openid-connect";
        return ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId(properties.clientId())
                .clientSecret(properties.clientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                // {baseUrl} comes from the request's scheme and host; Keycloak's exact redirectUris
                // list is the guard. See the forwarded-headers TODO in SecurityConfiguration.
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email")
                .clientSettings(ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
                .issuerUri(issuer)
                .authorizationUri(endpoints + "/auth")
                .tokenUri(endpoints + "/token")
                .jwkSetUri(endpoints + "/certs")
                .userNameAttributeName(IdTokenClaimNames.SUB)
                .providerConfigurationMetadata(Map.of("end_session_endpoint", endpoints + "/logout"))
                .clientName("Keycloak")
                .build();
    }
}
