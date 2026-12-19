-- Phase 6, PostgreSQL only. Two guards that the ledger leans on.

-- One live manager card per request and manager, however often the panel is opened.
CREATE UNIQUE INDEX ux_action_decide_live ON action_request (actor_employee_id, horilla_request_id)
    WHERE kind = 'decide' AND status IN ('open', 'confirmed', 'sending');

-- The audit cannot be changed: no UPDATE, DELETE or TRUNCATE, for any role, the owner included.
CREATE FUNCTION action_audit_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'action_audit is append-only';
END
$$;
CREATE TRIGGER action_audit_no_change BEFORE UPDATE OR DELETE ON action_audit
    FOR EACH ROW EXECUTE FUNCTION action_audit_append_only();
CREATE TRIGGER action_audit_no_truncate BEFORE TRUNCATE ON action_audit
    FOR EACH STATEMENT EXECUTE FUNCTION action_audit_append_only();
