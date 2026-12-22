package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.weddingflow.shared.ProblemType;

/** API.md §A4 on the BFF chain: the JSON cap on the bytes received, multipart on the declared length. */
class RequestBodyLimitFilterTest {

    private final ProblemResponseWriter problems = mock(ProblemResponseWriter.class);
    private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter(problems);

    @Test
    void a_json_body_at_the_cap_reaches_the_controller_unchanged() throws Exception {
        byte[] body = json(RequestBodyLimitFilter.MAX_JSON);
        AtomicReference<byte[]> seen = new AtomicReference<>();

        filter.doFilter(request("POST", "application/json", body, false), new MockHttpServletResponse(),
                (req, res) -> seen.set(req.getInputStream().readAllBytes()));

        assertThat(seen.get()).isEqualTo(body);
        verify(problems, never()).write(any(), any(), any(), anyString());
    }

    @Test
    void a_json_body_one_byte_over_the_cap_is_413_even_without_a_content_length() throws Exception {
        for (boolean declared : new boolean[] {true, false}) {
            AtomicReference<Boolean> reached = new AtomicReference<>(false);
            HttpServletRequest request = request("PUT", "application/merge-patch+json",
                    json(RequestBodyLimitFilter.MAX_JSON + 1), !declared);

            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> reached.set(true));

            assertThat(reached.get()).as("declared length: " + declared).isFalse();
        }
        verify(problems, org.mockito.Mockito.times(2)).write(any(HttpServletRequest.class),
                any(HttpServletResponse.class), eq(ProblemType.PAYLOAD_TOO_LARGE), anyString());
    }

    @Test
    void a_body_with_no_content_type_is_capped_like_json() throws Exception {
        AtomicReference<Boolean> reached = new AtomicReference<>(false);

        filter.doFilter(request("POST", null, json(RequestBodyLimitFilter.MAX_JSON + 1), true),
                new MockHttpServletResponse(), (req, res) -> reached.set(true));

        assertThat(reached.get()).isFalse();
        verify(problems).write(any(), any(), eq(ProblemType.PAYLOAD_TOO_LARGE), anyString());
    }

    @Test
    void multipart_is_checked_on_its_declared_length_and_left_to_the_container_to_parse() throws Exception {
        MockHttpServletRequest within = request("POST", "multipart/form-data; boundary=x",
                new byte[RequestBodyLimitFilter.MAX_MULTIPART], false);
        AtomicReference<Object> passed = new AtomicReference<>();
        filter.doFilter(within, new MockHttpServletResponse(), (req, res) -> passed.set(req));
        assertThat(passed.get()).as("the original request, unread").isSameAs(within);

        AtomicReference<Boolean> reached = new AtomicReference<>(false);
        filter.doFilter(request("POST", "multipart/form-data; boundary=x",
                new byte[RequestBodyLimitFilter.MAX_MULTIPART + 1], false), new MockHttpServletResponse(),
                (req, res) -> reached.set(true));
        assertThat(reached.get()).isFalse();
        verify(problems).write(any(), any(), eq(ProblemType.PAYLOAD_TOO_LARGE), anyString());
    }

    @Test
    void requests_without_a_body_pass_untouched() throws Exception {
        MockHttpServletRequest get = request("GET", null, new byte[0], false);
        AtomicReference<Object> passed = new AtomicReference<>();
        filter.doFilter(get, new MockHttpServletResponse(), (req, res) -> passed.set(req));
        assertThat(passed.get()).isSameAs(get);
    }

    private static byte[] json(int size) {
        byte[] body = new byte[size];
        Arrays.fill(body, (byte) ' ');
        byte[] object = "{}".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(object, 0, body, 0, object.length);
        return body;
    }

    /** {@code chunked}: no {@code Content-Length}, as a chunked or HTTP/2 body arrives. */
    private static MockHttpServletRequest request(String method, String contentType, byte[] body, boolean chunked) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/v1/weddings") {
            @Override
            public long getContentLengthLong() {
                return chunked ? -1 : super.getContentLengthLong();
            }

            @Override
            public int getContentLength() {
                return chunked ? -1 : super.getContentLength();
            }
        };
        if (contentType != null) {
            request.setContentType(contentType);
        }
        request.setContent(body);
        return request;
    }
}
