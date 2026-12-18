package com.weddingflow.platform.idempotency;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;

/** {@link IdempotentExecutor} on {@code platform.idempotency_key} (DATABASE_DESIGN §4.6). */
@Component
class JdbcIdempotentExecutor implements IdempotentExecutor {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final TenantContext tenant;

    JdbcIdempotentExecutor(JdbcClient jdbc, JsonMapper json, TenantContext tenant) {
        this.jdbc = jdbc;
        this.json = json;
        this.tenant = tenant;
    }

    private record Existing(UUID userId, byte[] requestHash, int status, String body) {
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public <R> IdempotentOutcome<R> execute(WeddingId wedding, IdempotencyKey key, String endpoint,
                                            RequestFingerprint fingerprint, Class<R> responseType,
                                            Supplier<StoredResponse<R>> work) {
        UserId user = tenant.user().orElseThrow(() -> new IllegalStateException("no user bound"));
        int inserted = jdbc.sql("""
                INSERT INTO platform.idempotency_key
                       (wedding_id, idem_key, user_id, endpoint, request_hash, response_status, created_at, expires_at)
                VALUES (:wedding, :key, :user, :endpoint, :hash, 0, now(), now() + interval '24 hours')
                ON CONFLICT (wedding_id, idem_key) DO NOTHING
                """)
                .param("wedding", wedding.value())
                .param("key", key.value())
                .param("user", user.value())
                .param("endpoint", endpoint)
                .param("hash", fingerprint.sha256())
                .update();
        if (inserted == 0) {
            Existing existing = existing(wedding, key).orElseThrow(
                    () -> new IllegalStateException("idempotency row vanished"));   // purged mid-request: retry
            if (!existing.userId().equals(user.value())
                    || !Arrays.equals(existing.requestHash(), fingerprint.sha256())) {
                throw new DomainProblem(ProblemType.IDEMPOTENCY_KEY_REUSED,
                        "This Idempotency-Key was already used for another request.");
            }
            if (existing.status() == 0) {
                // Can't be committed (DATABASE_DESIGN §4.6): treated as a server error, never replayed.
                throw new IllegalStateException("committed idempotency placeholder");
            }
            R body = existing.body() == null ? null : json.readValue(existing.body(), responseType);
            return new IdempotentOutcome.Replayed<>(new StoredResponse<>(existing.status(), body));
        }
        StoredResponse<R> response = work.get();
        int completed = jdbc.sql("""
                UPDATE platform.idempotency_key
                   SET response_status = :status, response_body = CAST(:body AS jsonb)
                 WHERE wedding_id = :wedding AND idem_key = :key AND response_status = 0
                """)
                .param("status", response.status())
                .param("body", response.body() == null ? null : json.writeValueAsString(response.body()))
                .param("wedding", wedding.value())
                .param("key", key.value())
                .update();
        if (completed != 1) {
            throw new IllegalStateException("idempotency placeholder not completed");
        }
        return new IdempotentOutcome.Executed<>(response);
    }

    private Optional<Existing> existing(WeddingId wedding, IdempotencyKey key) {
        return jdbc.sql("""
                SELECT user_id, request_hash, response_status, response_body::text
                  FROM platform.idempotency_key WHERE wedding_id = :wedding AND idem_key = :key
                """)
                .param("wedding", wedding.value())
                .param("key", key.value())
                .query((rs, row) -> new Existing(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getInt(3),
                        rs.getString(4)))
                .optional();
    }
}
