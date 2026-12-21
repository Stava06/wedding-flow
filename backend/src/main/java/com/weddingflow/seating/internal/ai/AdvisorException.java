package com.weddingflow.seating.internal.ai;

/** A proposal that failed with a closed code; the message is the code only (never PII or the API's text). */
public class AdvisorException extends RuntimeException {

    private final AdvisorFailure failure;
    private final transient AdvisorReply.Usage usage;

    public AdvisorException(AdvisorFailure failure, AdvisorReply.Usage usage) {
        super(failure.name(), null, false, false);
        this.failure = failure;
        this.usage = usage;
    }

    public AdvisorFailure failure() {
        return failure;
    }

    public AdvisorReply.Usage usage() {
        return usage;
    }
}
