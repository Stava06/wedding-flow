package com.weddingflow.notification.internal.app;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * {@code weddingflow.notification.*}: the email worker (HLD §10, LLD §7.5).
 *
 * @param from              sender address, e.g. {@code WeddingFlow <no-reply@example.org>}
 * @param batchSize         rows claimed per pass (≤ 100, the claim function's own clamp)
 * @param lease             claim lease; an expired lease makes the row claimable again (clamped
 *                          to 1–15 minutes in the database)
 * @param dailyQuota        sends per UTC day (ADR-006: Resend's free tier allows 100); the rest
 *                          stays queued for the next day
 * @param sendInterval      minimum gap between two sends of one worker (provider rate limit)
 * @param pollInterval      period of the scheduled dispatcher (HLD §10: 5 s)
 * @param credentialsPause  how long the worker pauses after the transport's credentials were
 *                          rejected; the next pass after it tries again
 */
@Validated
@ConfigurationProperties("weddingflow.notification")
public record NotificationProperties(@NotBlank String from,
                                     @Min(1) @Max(100) int batchSize,
                                     @NotNull Duration lease,
                                     @Min(1) int dailyQuota,
                                     @NotNull Duration sendInterval,
                                     @NotNull Duration pollInterval,
                                     @NotNull Duration credentialsPause) {
}
