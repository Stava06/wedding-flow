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
 *   <li>{@code HALL_FULL}: {@code NO_ROOM} while the plan has as many tables as the hall's table
 *       limit allows (D-118): raising the limit or the table sizes would make room.</li>
 * </ul>
 */
public enum UnplacedReason {
    NO_ROOM, RULE_CONFLICT, NOT_PLACEABLE, TABLE_GONE, HALL_FULL;

    /**
     * D-118: {@code NO_ROOM} becomes {@code HALL_FULL} when the hall's table limit is set and the
     * plan, after the suggestion's table changes, has reached it. Other reasons are kept.
     */
    public UnplacedReason inHall(Integer maxTables, int tablesAfter) {
        return this == NO_ROOM && maxTables != null && tablesAfter >= maxTables ? HALL_FULL : this;
    }
}
