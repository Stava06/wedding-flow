package com.weddingflow.seating.internal.ai;

/** The advisor when no provider is configured (D-113): the feature is off and nothing is sent (SEAT-18). */
final class DisabledSeatingAdvisor implements SeatingAdvisor {

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public AdvisorReply propose(AdvisorRequest request) {
        throw new AdvisorException(AdvisorFailure.AI_UNAVAILABLE, AdvisorReply.Usage.NONE);
    }
}
