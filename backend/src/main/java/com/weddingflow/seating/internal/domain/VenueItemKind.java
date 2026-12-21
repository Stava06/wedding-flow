package com.weddingflow.seating.internal.domain;

/**
 * A fixed item of the hall on the floor map (D-99, SEAT-16), with the size a new one gets when the
 * request leaves it out (canvas units; the SPA's grid step is 200). The couple's table is not a
 * venue item: guests can sit at it, so it is a real table with {@code coupleTable} set.
 */
public enum VenueItemKind {
    DANCE_FLOOR(400, 400), STAGE(400, 150), BAR(300, 100), ENTRANCE(200, 50);

    private final int defaultWidth;
    private final int defaultHeight;

    VenueItemKind(int defaultWidth, int defaultHeight) {
        this.defaultWidth = defaultWidth;
        this.defaultHeight = defaultHeight;
    }

    public int defaultWidth() {
        return defaultWidth;
    }

    public int defaultHeight() {
        return defaultHeight;
    }
}
