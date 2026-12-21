/**
 * In-memory token buckets for the app's rate limits (API.md §A8, D-41, LLD §9.1): one instance,
 * no dependency (Bucket4j would be one). {@link com.weddingflow.platform.ratelimit.RateLimiter}
 * holds every bucket of §A8; {@link com.weddingflow.platform.ratelimit.RateLimitExceeded} is the
 * 429. Exposed as the named interface {@code platform::ratelimit}. Move to PostgreSQL if the app is
 * ever scaled out (HLD §9.2).
 */
@NamedInterface("ratelimit")
package com.weddingflow.platform.ratelimit;

import org.springframework.modulith.NamedInterface;
