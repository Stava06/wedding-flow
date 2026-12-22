package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * THREAT_MODEL TM-I5 (AT-07) for the errors that never reach Spring MVC's Problem mapping: requests
 * the security firewall or Tomcat itself rejects. Over real HTTP, because MockMvc skips both the
 * connector and the error dispatch. Whatever the body, it must not name the server, a class, a
 * stack frame or SQL.
 */
class ErrorResponseLeakIT extends AbstractPostgresIT {

    @LocalServerPort
    int port;

    @Test
    void requests_rejected_before_spring_mvc_leak_no_internals() throws Exception {
        String[] requestLines = {
            "GET /api/v1/users/me;jsessionid=x HTTP/1.1",           // firewall: semicolon
            "GET /api/v1/%2e%2e/users/me HTTP/1.1",                 // firewall: encoded dot segment
            "GET /api/v1/users/me%00 HTTP/1.1",                     // Tomcat: encoded NUL
            "GET /api/v1/users/me?q=<script>| HTTP/1.1",            // Tomcat: invalid query characters
            "POST /api/v1/weddings HTTP/1.1\r\nContent-Length: abc", // Tomcat: malformed header
        };
        for (String requestLine : requestLines) {
            String response = send(requestLine);
            String status = response.lines().findFirst().orElse("");
            assertThat(status).as(requestLine).matches("HTTP/1\\.1 4\\d\\d.*");
            assertThat(response).as(requestLine)
                    .doesNotContainIgnoringCase("exception")
                    .doesNotContainIgnoringCase("tomcat")
                    .doesNotContain("org.", "java.", "at com.", "SQL", "\"trace\"", "\"message\"")
                    .doesNotContainIgnoringCase("Server:");
        }
    }

    /**
     * The firewall's rejections reach the {@code /error} dispatch, which answers a catalog Problem.
     * (An encoded NUL, an invalid query character or a malformed header is refused by Tomcat's
     * connector before any servlet runs, so those keep Tomcat's bare page; the test above covers them.)
     */
    @Test
    void firewall_rejections_answer_a_catalog_problem() throws Exception {
        String[] requestLines = {
            "GET /api/v1/users/me;jsessionid=x HTTP/1.1",
            "GET /api/v1/%2e%2e/users/me HTTP/1.1",
        };
        for (String requestLine : requestLines) {
            String response = send(requestLine);
            assertThat(response.lines().findFirst().orElse("")).as(requestLine).startsWith("HTTP/1.1 400");
            assertThat(response).as(requestLine)
                    .containsIgnoringCase("Content-Type: application/problem+json")
                    .containsIgnoringCase("Cache-Control: no-store")
                    .containsIgnoringCase("X-Content-Type-Options: nosniff")
                    .contains("\"code\":\"VALIDATION_FAILED\"")
                    .doesNotContain("\"timestamp\"", "\"error\"");
        }
    }

    private String send(String requestHead) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            OutputStream out = socket.getOutputStream();
            out.write((requestHead + "\r\nHost: localhost\r\nAccept: */*\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = socket.getInputStream();
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }
}
