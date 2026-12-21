package com.weddingflow.platform.openapi;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;

import com.weddingflow.platform.web.ProblemTypes;
import com.weddingflow.shared.ProblemType;

/**
 * Code-first contract settings (D-12, API.md §C1): document metadata, the {@code bffSession}
 * and {@code invitationToken} (public RSVP) security schemes, one shared {@code Problem} schema, and the {@code x-problem-types} extension
 * derived from {@link ProblemTypes}. The generated document is committed as
 * {@code contracts/openapi.yaml} and checked for drift in CI.
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    static final String PROBLEM_SCHEMA = "Problem";
    static final String PROBLEM_MEDIA_TYPE = "application/problem+json";
    static final String BFF_SESSION = "bffSession";
    static final String INVITATION_TOKEN = "invitationToken";

    @Bean
    OpenAPI weddingFlowOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("WeddingFlow API")
                        .version("v1")
                        .description("WeddingFlow REST API. Design: docs/api/API.md; Problem types: "
                                + "docs/api/PROBLEM_TYPES.md."))
                // Same origin only (HLD §7.4): a relative server keeps the spec host-independent.
                .servers(List.of(new Server().url("/")))
                .components(new Components()
                        .addSecuritySchemes(BFF_SESSION, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.COOKIE)
                                .name("__Host-SESSION")
                                .description("BFF session cookie set after the OIDC login (ADR-004)."))
                        .addSecuritySchemes(INVITATION_TOKEN, new SecurityScheme()
                                .type(SecurityScheme.Type.APIKEY)
                                .in(SecurityScheme.In.HEADER)
                                .name("Authorization")
                                .description("Public RSVP only (D-22): 'Invitation <token>', the 43 base64url "
                                        + "characters from the link's fragment (/rsvp#<token>). Never logged."))
                        .addSchemas(PROBLEM_SCHEMA, problemSchema()))
                .addSecurityItem(new SecurityRequirement().addList(BFF_SESSION));
    }

    @Bean
    OperationCustomizer problemTypesCustomizer() {
        return (operation, handlerMethod) -> {
            ProblemTypes annotation = handlerMethod.getMethodAnnotation(ProblemTypes.class);
            if (annotation == null) {
                return operation;
            }
            List<ProblemType> types = withSessionRateLimit(Arrays.asList(annotation.value()));
            operation.addExtension("x-problem-types", types.stream().map(ProblemType::slug).toList());
            ApiResponses responses = operation.getResponses() == null ? new ApiResponses() : operation.getResponses();
            Map<Integer, List<ProblemType>> byStatus = types.stream()
                    .collect(Collectors.groupingBy(ProblemType::status, TreeMap::new, Collectors.toList()));
            byStatus.forEach((status, sameStatus) -> {
                ApiResponse response = new ApiResponse()
                        .description(sameStatus.stream().map(ProblemType::title).collect(Collectors.joining("; ")))
                        .content(new Content().addMediaType(PROBLEM_MEDIA_TYPE, new MediaType()
                                .schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM_SCHEMA))));
                if (status == 429) {
                    // API.md §A8: every rate-limited answer says when to try again.
                    response.addHeaderObject("Retry-After", new Header()
                            .description("Seconds until the next request can be accepted")
                            .required(true)
                            .schema(new IntegerSchema().minimum(BigDecimal.ONE)));
                }
                responses.addApiResponse(String.valueOf(status), response);
            });
            operation.setResponses(responses);
            return operation;
        };
    }

    /**
     * U1 (API.md §A8) applies to every operation behind the session, which is every operation that
     * lists {@code unauthenticated}: {@code rate-limited} is added to those that don't list it,
     * before {@code temporarily-unavailable} (or last), so no annotation can forget it.
     */
    static List<ProblemType> withSessionRateLimit(List<ProblemType> declared) {
        if (!declared.contains(ProblemType.UNAUTHENTICATED) || declared.contains(ProblemType.RATE_LIMITED)) {
            return declared;
        }
        List<ProblemType> types = new ArrayList<>(declared);
        int at = types.indexOf(ProblemType.TEMPORARILY_UNAVAILABLE);
        types.add(at < 0 ? types.size() : at, ProblemType.RATE_LIMITED);
        return types;
    }

    /**
     * API.md §B: every create answers 201 with a {@code Location} header. springdoc derives the 201
     * from {@code @ResponseStatus(CREATED)} but knows nothing of the header, so every documented
     * 201 gets it here; a create can't forget it.
     */
    @Bean
    OperationCustomizer createdLocationCustomizer() {
        return (operation, handlerMethod) -> {
            ApiResponse created = operation.getResponses() == null ? null : operation.getResponses().get("201");
            if (created != null) {
                created.addHeaderObject("Location", new Header()
                        .description("URL of the created resource")
                        .required(true)
                        .schema(new StringSchema().format("uri-reference")));
            }
            return operation;
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Schema<?> problemSchema() {
        Map<String, Schema> properties = new LinkedHashMap<>();
        properties.put("type", new StringSchema().format("uri").description("https://<app-domain>/problems/<slug>"));
        properties.put("title", new StringSchema());
        properties.put("status", new IntegerSchema());
        properties.put("detail", new StringSchema());
        properties.put("instance", new StringSchema());
        properties.put("code", new StringSchema().description("UPPER_SNAKE machine code"));
        properties.put("traceId", new StringSchema());
        properties.put("errors", new ArraySchema().items(new ObjectSchema()
                .addProperty("pointer", new StringSchema())
                .addProperty("code", new StringSchema())
                .addProperty("detail", new StringSchema()))
                .description("validation-failed only"));
        Schema<?> schema = new ObjectSchema()
                .description("RFC 9457 Problem Details; catalog in docs/api/PROBLEM_TYPES.md");
        schema.setProperties((Map) properties);
        schema.setRequired(List.of("type", "title", "status", "code"));
        return schema;
    }
}
