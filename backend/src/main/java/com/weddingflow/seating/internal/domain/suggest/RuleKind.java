package com.weddingflow.seating.internal.domain.suggest;

/**
 * D-104 (a): a hard rule between two subjects. {@code TOGETHER}: every seated guest of both
 * subjects sits at one table. {@code APART}: no guest of one subject shares a table with a guest of
 * the other (a guest in both subjects isn't apart from themselves).
 */
public enum RuleKind {
    TOGETHER, APART
}
