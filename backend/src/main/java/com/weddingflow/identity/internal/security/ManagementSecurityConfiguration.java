package com.weddingflow.identity.internal.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.support.WebApplicationContextUtils;

import com.weddingflow.platform.web.ApiSecurityHeaders;

/**
 * The management server's filter chain (D-65). Actuator runs on its own port
 * ({@code management.server.port}, {@code WF_MANAGEMENT_PORT}) for Compose, Caddy and deploy
 * health checks; Boot hands the application's {@code springSecurityFilterChain} to that child
 * context too, so this chain decides every request the management server receives:
 *
 * <ul>
 *   <li>{@code GET /actuator/health} and its groups ({@code /liveness}, {@code /readiness}) are
 *       open, status only ({@code show-details}/{@code show-components: never});</li>
 *   <li>{@code GET /actuator/metrics} and {@code /actuator/metrics/{name}} are open (OPERATIONS
 *       §7.3): meter names and low-cardinality tags only, no ids or personal data. The port is
 *       never published, so only the host or the container network reaches it;</li>
 *   <li>everything else is 403: stateless, no session, no login, no CSRF (nothing is writable).</li>
 * </ul>
 * On the application port this chain never matches, so the BFF chain's {@code denyAll()} keeps
 * blocking {@code /actuator/**} there. If the management port were set equal to the server port,
 * there would be no management context, this chain would match nothing and health would be
 * blocked too: fail closed.
 */
@Configuration(proxyBeanMethods = false)
class ManagementSecurityConfiguration {

    @Bean
    @Order(0)
    SecurityFilterChain managementChain(HttpSecurity http) throws Exception {
        RequestMatcher readable = EndpointRequest.to("health", "metrics");   // and their sub-paths
        http.securityMatcher(ManagementSecurityConfiguration::onManagementServer)
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(request -> HttpMethod.GET.matches(request.getMethod())
                                && readable.matches(request)).permitAll()
                        .anyRequest().denyAll())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .csrf(c -> c.disable())
                .logout(l -> l.disable())
                .headers(ApiSecurityHeaders::apply)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.FORBIDDEN))
                        .accessDeniedHandler((request, response, denied) ->
                                response.sendError(HttpStatus.FORBIDDEN.value())));
        return http.build();
    }

    /** True only for requests served by the management child context's web server. */
    static boolean onManagementServer(HttpServletRequest request) {
        WebApplicationContext context = WebApplicationContextUtils.findWebApplicationContext(request.getServletContext());
        return context != null
                && WebServerApplicationContext.hasServerNamespace(context, WebServerNamespace.MANAGEMENT.getValue());
    }
}
