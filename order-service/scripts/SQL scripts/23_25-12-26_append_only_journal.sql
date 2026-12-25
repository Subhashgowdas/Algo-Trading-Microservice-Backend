-- 25/12/26 · order-service · the order journal is append-only in the database itself
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/23_25-12-26_append_only_journal.sql"
-- Needs: SQL 15 (paper and live schemas). No restart needed.
--
-- order_events (live and paper): a line, once written, cannot be changed or deleted, whoever is logged in, so
--     the record of what was done with money holds even against a bug or a hand-typed statement. order-service
--     only ever adds lines. To correct the past, add a line; to remove a test database's lines, drop the database.
-- idx_order_events_at: the journal read by notification-service (up to which line is it settled) stays quick.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

CREATE FUNCTION public.refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '%.% is append-only: % refused', TG_TABLE_SCHEMA, TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER order_events_append_only BEFORE UPDATE OR DELETE ON live.order_events
    FOR EACH ROW EXECUTE FUNCTION public.refuse_change();
CREATE TRIGGER order_events_no_truncate BEFORE TRUNCATE ON live.order_events
    FOR EACH STATEMENT EXECUTE FUNCTION public.refuse_change();
CREATE TRIGGER order_events_append_only BEFORE UPDATE OR DELETE ON paper.order_events
    FOR EACH ROW EXECUTE FUNCTION public.refuse_change();
CREATE TRIGGER order_events_no_truncate BEFORE TRUNCATE ON paper.order_events
    FOR EACH STATEMENT EXECUTE FUNCTION public.refuse_change();

CREATE INDEX idx_order_events_at ON live.order_events  (at, id);
CREATE INDEX idx_order_events_at ON paper.order_events (at, id);

COMMIT;
