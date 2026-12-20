/**
 * In-memory token buckets for the app's rate limits (API.md §A8, D-41, LLD §9.1): one instance,
 * no dependency (Bucket4j would be one). Exposed as the named interface
 * {@code platform::ratelimit}. Move to PostgreSQL if the app is ever scaled out (HLD §9.2).
 */
@NamedInterface("ratelimit")
package com.weddingflow.platform.ratelimit;

import org.springframework.modulith.NamedInterface;
