package com.weddingflow.notification.internal.app;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;

/**
 * Test provider for every kind. Renders a fixed email, or the outcome registered for a content
 * reference; records the wedding bound in {@link TenantContext} at render time.
 */
public final class StubContentProvider implements EmailContentProvider {

    private final TenantContext tenantContext;
    private final Map<UUID, RenderOutcome> outcomes = new ConcurrentHashMap<>();
    private final Map<UUID, RuntimeException> failures = new ConcurrentHashMap<>();
    private final List<RenderRequest> requests = new CopyOnWriteArrayList<>();
    private final List<Optional<WeddingId>> boundWeddings = new CopyOnWriteArrayList<>();
    private volatile Consumer<RenderRequest> beforeRender = request -> { };

    public StubContentProvider(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    @Override
    public Set<EmailKind> kinds() {
        return EnumSet.allOf(EmailKind.class);
    }

    @Override
    public RenderOutcome render(RenderRequest request) {
        requests.add(request);
        boundWeddings.add(tenantContext.wedding());
        beforeRender.accept(request);
        RuntimeException failure = failures.get(request.contentRef());
        if (failure != null) {
            throw failure;
        }
        return outcomes.getOrDefault(request.contentRef(), new RenderOutcome.Render(
                "Subject " + request.contentRef(), "Text for " + request.contentRef(),
                "<p>HTML for " + request.contentRef() + "</p>", Optional.of("couple@example.test")));
    }

    public void answer(UUID contentRef, RenderOutcome outcome) {
        outcomes.put(contentRef, outcome);
    }

    public void fail(UUID contentRef, RuntimeException failure) {
        failures.put(contentRef, failure);
    }

    /** Runs before rendering, e.g. to simulate a concurrent change while the worker renders. */
    public void onRender(Consumer<RenderRequest> hook) {
        this.beforeRender = hook;
    }

    public List<RenderRequest> requests() {
        return List.copyOf(requests);
    }

    public List<Optional<WeddingId>> boundWeddings() {
        return List.copyOf(boundWeddings);
    }

    public void reset() {
        outcomes.clear();
        failures.clear();
        requests.clear();
        boundWeddings.clear();
        beforeRender = request -> { };
    }
}
