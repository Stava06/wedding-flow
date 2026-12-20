package com.weddingflow.seating.internal.app;

/** A guest's RSVP answer as seating sees it (API.md §B9 {@code SeatingGuest.rsvpStatus}). */
public enum RsvpStatus {
    ATTENDING, DECLINED, NO_ANSWER
}
