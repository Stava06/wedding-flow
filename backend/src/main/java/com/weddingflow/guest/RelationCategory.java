package com.weddingflow.guest;

/**
 * D-116: the built-in relations, and the category of every owner-defined relation type ("Army" →
 * {@link #FRIENDS}). The seating helpers work on the category: family tables near the couple's
 * table, friends tables that may grow (D-115). Stored as text (V19).
 */
public enum RelationCategory {
    FAMILY, FRIENDS, WORK, OTHER
}
