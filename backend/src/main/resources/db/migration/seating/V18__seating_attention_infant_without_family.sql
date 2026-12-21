-- V18: seating — a second needs-attention reason, INFANT_WITHOUT_FAMILY (D-111 amendment,
-- 2026-12-21; PRD SEAT-24, SEAT-7).
-- Design: docs/database/DATABASE_DESIGN.md §4.5 (seating.seat_assignment);
--         docs/database/CONCURRENCY.md §2a, §6; docs/architecture/LLD.md §6.5.
-- Version assigned by the orchestrator (MIGRATIONS §3). V17 is reserved for the floor-map rotation
-- (D-108): under outOfOrder=false this file must merge after V17.
--
-- A seated infant whose table no longer holds an attending non-infant member of its household
-- (an adult changed to an infant, a parent moved to another household, deleted or erased, or every
-- non-infant declined) keeps its seat and is flagged with this reason instead of being blocked.
-- One reason per seat: DECLINED (the infant's own decline, D-15) wins over INFANT_WITHOUT_FAMILY.
-- Existing rows only hold DECLINED or NULL, so the new constraint validates without a rewrite; no
-- existing seat is flagged here: the application reconciles the flag on the next change at the
-- table (the feature ships before any shared environment holds data, PROJECT_STATUS).

SET lock_timeout = '5s';

ALTER TABLE seating.seat_assignment
  DROP CONSTRAINT ck_seat_assignment_attention_reason,
  ADD CONSTRAINT ck_seat_assignment_attention_reason
    CHECK (attention_reason IN ('DECLINED', 'INFANT_WITHOUT_FAMILY'));
