-- Check the application tables when adopting a database made by Django.
LOCK TABLE banking_administrator, banking_customer, banking_account, banking_moneyreview,
    banking_posting, banking_auditevent, banking_loginbucket IN ACCESS SHARE MODE;

CREATE OR REPLACE FUNCTION banking_reject_history_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'BANK transaction and audit history are append-only'
        USING ERRCODE = 'check_violation';
END;
$$;

DROP TRIGGER IF EXISTS banking_posting_append_only ON banking_posting;
CREATE TRIGGER banking_posting_append_only BEFORE UPDATE OR DELETE ON banking_posting
FOR EACH ROW EXECUTE FUNCTION banking_reject_history_change();

DROP TRIGGER IF EXISTS banking_audit_append_only ON banking_auditevent;
CREATE TRIGGER banking_audit_append_only BEFORE UPDATE OR DELETE ON banking_auditevent
FOR EACH ROW EXECUTE FUNCTION banking_reject_history_change();
