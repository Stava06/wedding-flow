package com.weddingflow.identity.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.WebApplicationContext;

/**
 * The management chain matches only requests served by the management child context (D-65). With
 * the management port equal to the server port Boot creates no child context, so the chain matches
 * nothing and the BFF chain's {@code denyAll()} also blocks health there: fail closed.
 */
class ManagementSecurityConfigurationTest {

    @Test
    void matchesRequestsOfTheManagementContext() {
        assertThat(ManagementSecurityConfiguration.onManagementServer(requestServedBy("management"))).isTrue();
    }

    @Test
    void neverMatchesTheApplicationContextSoEqualPortsFailClosed() {
        // The main server's context has no namespace; with equal ports it serves /actuator itself.
        assertThat(ManagementSecurityConfiguration.onManagementServer(requestServedBy(null))).isFalse();
    }

    @Test
    void neverMatchesWithoutAWebApplicationContext() {
        assertThat(ManagementSecurityConfiguration.onManagementServer(new MockHttpServletRequest())).isFalse();
    }

    private static MockHttpServletRequest requestServedBy(String serverNamespace) {
        ServletWebServerApplicationContext context = new ServletWebServerApplicationContext();
        context.setServerNamespace(serverNamespace);
        MockServletContext servletContext = new MockServletContext();
        servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context);
        return new MockHttpServletRequest(servletContext);
    }
}
