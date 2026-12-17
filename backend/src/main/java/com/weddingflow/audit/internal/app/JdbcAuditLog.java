package com.weddingflow.audit.internal.app;

import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.audit.internal.persistence.AuditRepository;
import com.weddingflow.audit.internal.persistence.AuditRepository.AuditRow;
import com.weddingflow.platform.web.TraceIds;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;

/**
 * {@link AuditLog} over JDBC (LLD §3.7). {@code MANDATORY} (LLD §7.1): the entry joins the
 * caller's transaction, so it is atomic with the audited change (HLD §4.2), and a call without a
 * transaction fails loudly instead of autocommitting. The request's trace id becomes the
 * {@code correlation_id} (TM-R1).
 */
@Service
class JdbcAuditLog implements AuditLog {

    /** {@link TraceIds} are 32 hex characters; anything else in the MDC is not stored. */
    private static final Pattern CORRELATION_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private final AuditRepository repository;

    JdbcAuditLog(AuditRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditEntry entry) {
        Optional<TargetRef> target = entry.target();
        repository.insert(new AuditRow(
                Ids.newId(),
                entry.weddingId().map(WeddingId::value).orElse(null),
                actorKind(entry.actor()),
                entry.actor() instanceof Actor.User user ? user.id().value() : null,
                entry.action().name(),
                target.map(TargetRef::type).orElse(null),
                target.map(TargetRef::id).orElse(null),
                detailsJson(entry.actor(), entry.details()),
                TraceIds.current().filter(id -> CORRELATION_ID.matcher(id).matches()).orElse(null)));
    }

    static String actorKind(Actor actor) {
        return switch (actor) {
            case Actor.User _ -> "USER";
            case Actor.GuestLink _ -> "GUEST_LINK";
            case Actor.System _ -> "SYSTEM";
        };
    }

    /**
     * {@code {"actor":{…},"counts":{…},"ids":{…}}}, members only when non-empty; null when all are
     * empty. Written by hand: every key is a validated identifier and every value a UUID, an
     * integer or a validated job name, so nothing needs escaping and the output is canonical.
     */
    static String detailsJson(Actor actor, AuditDetails details) {
        StringJoiner members = new StringJoiner(",", "{", "}");
        switch (actor) {
            case Actor.GuestLink link -> members.add("\"actor\":" + object(Map.of("invitationId",
                    quote(link.invitation().value()))));
            case Actor.System job -> members.add("\"actor\":" + object(Map.of("job", quote(job.job()))));
            case Actor.User _ -> { }
        }
        if (!details.counts().isEmpty()) {
            members.add("\"counts\":" + object(details.counts()));
        }
        if (!details.ids().isEmpty()) {
            members.add("\"ids\":" + object(details.ids().entrySet().stream()
                    .collect(Collectors.toMap(Map.Entry::getKey, e -> quote(e.getValue())))));
        }
        return members.length() == 2 ? null : members.toString();
    }

    private static String object(Map<String, ?> values) {
        StringJoiner json = new StringJoiner(",", "{", "}");
        values.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> json.add(quote(e.getKey()) + ":" + e.getValue()));
        return json.toString();
    }

    private static String quote(Object value) {
        return "\"" + value + "\"";
    }
}
