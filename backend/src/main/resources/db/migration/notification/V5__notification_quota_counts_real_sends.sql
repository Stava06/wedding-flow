-- V5: notification — the daily quota counts only messages the provider accepted (#30 review
-- follow-up; owner: "Quota counts real sends"). Forward fix: V4 is applied and immutable.
-- Design: docs/database/TENANCY_AND_SECURITY.md §4.3 (sent_count_today), ADR-006 (daily cap).
--
-- V4 counted every attempt except CANCELLED, so failures that never reached the provider
-- (RENDER_ERROR, NO_CONTENT_PROVIDER, RENDER_INVALID, SMTP_CONNECT, ...) used up the quota: a
-- content provider failing in a loop could burn up to 6 x N of a 100/day cap. Only SENT attempts
-- count now. A provider rejection (a 5xx reply) isn't a send and doesn't count either; a timeout
-- after the provider accepted the DATA may have counted on the provider's side but not here,
-- which can undercount by such timeouts (rare, and the provider enforces its own cap anyway).
--
-- Runs as wf_owner. CREATE OR REPLACE keeps the function's owner and privileges; they are
-- restated below exactly as in V4 so this migration alone shows the function's full contract.

SET lock_timeout = '5s';

CREATE OR REPLACE FUNCTION notification.sent_count_today()
  RETURNS integer
  LANGUAGE sql STABLE SECURITY DEFINER
  SET search_path = pg_catalog, pg_temp
  AS $$
    SELECT pg_catalog.count(*)::integer
      FROM notification.email_attempt a
     WHERE a.attempted_at >= (pg_catalog.date_trunc('day', pg_catalog.now() AT TIME ZONE 'UTC')
                              AT TIME ZONE 'UTC')
       AND a.outcome = 'SENT'
  $$;
ALTER FUNCTION notification.sent_count_today() OWNER TO wf_owner;
REVOKE ALL ON FUNCTION notification.sent_count_today() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION notification.sent_count_today() TO wf_app;
