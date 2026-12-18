package com.weddingflow.guest.internal.app;

/** A validated page request (API.md §A3): {@code page} ≥ 0, {@code size} 1–100. */
public record PageRequest(int page, int size) {

    public long offset() {
        return (long) page * size;
    }
}
