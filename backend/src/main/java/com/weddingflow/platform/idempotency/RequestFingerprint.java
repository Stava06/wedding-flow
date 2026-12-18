package com.weddingflow.platform.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * SHA-256 of method, route template and the canonical request body (LLD §2.2): a replay must
 * carry the same request. The caller builds the canonical body deterministically (for example the
 * request record serialized with sorted keys), so whitespace and key order don't matter.
 */
public record RequestFingerprint(byte[] sha256) {

    public static RequestFingerprint of(String method, String routeTemplate, String canonicalBody) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((method + '\n' + routeTemplate + '\n' + canonicalBody).getBytes(StandardCharsets.UTF_8));
            return new RequestFingerprint(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    public RequestFingerprint {
        sha256 = sha256.clone();
    }

    @Override
    public byte[] sha256() {
        return sha256.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RequestFingerprint f && MessageDigest.isEqual(sha256, f.sha256);
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(sha256);
    }

    @Override
    public String toString() {
        return "RequestFingerprint[sha256]";
    }
}
