package com.weddingflow.platform.web;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

/**
 * A body cap on the bytes actually received, not only on {@code Content-Length} (PR #60 review): a
 * chunked body, or one with no length, is read up to one byte past the cap before anything else
 * touches it. Within the cap the request is replayed from memory, so the controller reads the same
 * bytes; over it the caller answers 413 without reading further. Used by the public chain (32 KB,
 * THREAT_MODEL TM-D1, API.md §B7) and the BFF chain ({@link RequestBodyLimitFilter}, 256 KB, API.md
 * §A4).
 *
 * <p>Only for bodies read through {@link #getInputStream()} or {@link #getReader()} (JSON): the
 * container parses form and multipart bodies from its own stream, which this wrapper can't replay.
 */
public final class BoundedBodyRequest extends HttpServletRequestWrapper {

    private final byte[] body;

    private BoundedBodyRequest(HttpServletRequest request, byte[] body) {
        super(request);
        this.body = body;
    }

    /**
     * The request with its body buffered, or empty when the body is larger than {@code maxBytes}
     * (declared or received). A request that declares an empty body is returned as it is; one with
     * no length (chunked, or HTTP/2 without {@code content-length}) is read like any other.
     */
    public static Optional<HttpServletRequest> of(HttpServletRequest request, int maxBytes) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            return Optional.empty();
        }
        if (declared == 0) {
            return Optional.of(request);
        }
        byte[] body;
        try (InputStream in = request.getInputStream()) {
            body = in.readNBytes(maxBytes + 1);
        }
        return body.length > maxBytes ? Optional.empty() : Optional.of(new BoundedBodyRequest(request, body));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("synchronous reads only");
            }

            @Override
            public int read() {
                return in.read();
            }

            @Override
            public int read(byte[] b, int off, int len) {
                return in.read(b, off, len);
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        String encoding = getCharacterEncoding();
        Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
        return new BufferedReader(new InputStreamReader(getInputStream(), charset));
    }
}
