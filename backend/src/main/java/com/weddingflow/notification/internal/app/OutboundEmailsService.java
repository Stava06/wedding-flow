package com.weddingflow.notification.internal.app;

import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.EnqueueResult;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.notification.internal.persistence.EmailQueueRepository;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

/**
 * {@link OutboundEmails} (LLD §3.6). {@code MANDATORY}: joins the caller's transaction, so the
 * queue row commits or rolls back with the caller's state change (LLD §7.1). Logs ids only.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class OutboundEmailsService implements OutboundEmails {

    private static final Logger log = LoggerFactory.getLogger(OutboundEmailsService.class);

    private final EmailQueueRepository repository;
    private final TenantContext tenantContext;
    private final EmailWakeUp wakeUp;

    OutboundEmailsService(EmailQueueRepository repository, TenantContext tenantContext, EmailWakeUp wakeUp) {
        this.repository = repository;
        this.tenantContext = tenantContext;
        this.wakeUp = wakeUp;
    }

    @Override
    public EnqueueResult enqueue(EmailRequest request) {
        Objects.requireNonNull(request, "request");
        requireBoundWedding(request.weddingId());
        UUID id = Ids.newId();
        EnqueueResult result = switch (request) {
            case EmailRequest.Keyed keyed ->
                    repository.insertKeyed(id, keyed) ? EnqueueResult.ENQUEUED : EnqueueResult.ALREADY_ENQUEUED;
            case EmailRequest.Coalesced coalesced ->
                    repository.upsertCoalesced(id, coalesced) ? EnqueueResult.ENQUEUED : EnqueueResult.COALESCED;
        };
        if (result == EnqueueResult.ENQUEUED) {
            log.debug("email queued: wedding={} kind={} message={}", request.weddingId(), request.kind(), id);
            wakeUp.afterCommit();
        }
        return result;
    }

    @Override
    public int cancel(WeddingId wedding, EmailKind kind, UUID contentRef) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(contentRef, "contentRef");
        requireBoundWedding(wedding);
        return repository.cancelPending(wedding.value(), kind, contentRef);
    }

    @Override
    public int cancelAll(WeddingId wedding) {
        requireBoundWedding(wedding);
        return repository.deleteAllOfWedding(wedding.value());
    }

    /**
     * The rows are wedding-owned: writing them for a wedding other than the one bound would be a
     * cross-tenant write. RLS (slice 7.6) rejects it in the database too; this fails earlier and
     * also before RLS exists.
     */
    private void requireBoundWedding(WeddingId wedding) {
        Objects.requireNonNull(wedding, "wedding");
        if (!tenantContext.wedding().map(wedding::equals).orElse(false)) {
            throw new IllegalStateException("email queue access for a wedding that isn't bound to the current context");
        }
    }
}
