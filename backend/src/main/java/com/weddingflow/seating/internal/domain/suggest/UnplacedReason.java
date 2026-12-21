package com.weddingflow.seating.internal.domain.suggest;

/**
 * Why a guest has no seat in a suggestion, or was skipped when one was applied (SEAT-18, SEAT-20).
 * <ul>
 *   <li>{@code NO_ROOM}: no table has a free seat for the guest's household.</li>
 *   <li>{@code RULE_CONFLICT}: tables have room, but the couple's hard rules (households together,
 *       TOGETHER/APART, pins) allow none of them.</li>
 *   <li>{@code NOT_PLACEABLE}: at apply, the guest is no longer attending, is gone, or was seated
 *       by someone else meanwhile.</li>
 *   <li>{@code TABLE_GONE}: at apply, the suggested table was deleted meanwhile.</li>
 * </ul>
 */
public enum UnplacedReason {
    NO_ROOM, RULE_CONFLICT, NOT_PLACEABLE, TABLE_GONE
}
