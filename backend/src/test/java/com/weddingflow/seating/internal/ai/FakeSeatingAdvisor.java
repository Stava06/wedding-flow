package com.weddingflow.seating.internal.ai;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * The AI in every test context: no test or CI run calls the Claude API (D-101). Switchable
 * availability, a scripted reply, the captured requests, and an optional gate that holds a run in
 * RUNNING until the test opens it.
 */
public class FakeSeatingAdvisor implements SeatingAdvisor {

    private volatile boolean available = true;
    private volatile Function<AdvisorRequest, AdvisorReply> responder = FakeSeatingAdvisor::nothing;
    private volatile CountDownLatch gate;
    private volatile java.time.Duration maxCallTime = java.time.Duration.ZERO;
    private final List<AdvisorRequest> requests = new CopyOnWriteArrayList<>();

    /** An empty proposal: the checker's greedy pass seats everyone it can. */
    public static AdvisorReply nothing(AdvisorRequest request) {
        return new AdvisorReply(List.of(), List.of(), List.of(), "A plan.",
                new AdvisorReply.Usage("fake", 10, 5, 0, 0));
    }

    public void reset() {
        available = true;
        responder = FakeSeatingAdvisor::nothing;
        gate = null;
        maxCallTime = java.time.Duration.ZERO;
        requests.clear();
    }

    public void available(boolean value) {
        available = value;
    }

    public void respond(Function<AdvisorRequest, AdvisorReply> value) {
        responder = value;
    }

    /** Holds every run until {@link #open()}. */
    public void hold() {
        gate = new CountDownLatch(1);
    }

    public void open() {
        CountDownLatch g = gate;
        if (g != null) {
            g.countDown();
        }
    }

    /** What the runner budgets for one call (the real advisors' wall-clock bound). */
    public void maxCallTime(java.time.Duration value) {
        maxCallTime = value;
    }

    @Override
    public java.time.Duration maxCallTime() {
        return maxCallTime;
    }

    public List<AdvisorRequest> requests() {
        return List.copyOf(requests);
    }

    @Override
    public boolean available() {
        return available;
    }

    @Override
    public AdvisorReply propose(AdvisorRequest request) {
        requests.add(request);
        CountDownLatch g = gate;
        if (g != null) {
            try {
                if (!g.await(30, TimeUnit.SECONDS)) {
                    throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
            }
        }
        return responder.apply(request);
    }
}
