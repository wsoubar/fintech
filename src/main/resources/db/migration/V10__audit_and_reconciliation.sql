CREATE TABLE audit_events (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
 actor_id uuid,
 action varchar(80) NOT NULL,
 resource varchar(80) NOT NULL,
 resource_id uuid,
 occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 result varchar(40) NOT NULL,
 correlation_id uuid NOT NULL,
 origin varchar(20) NOT NULL CHECK(origin IN ('BUSINESS','HTTP','BACKFILL'))
);
CREATE INDEX audit_time ON audit_events(occurred_at DESC,id DESC);
CREATE INDEX audit_correlation ON audit_events(correlation_id);
CREATE TRIGGER immutable_audit BEFORE UPDATE OR DELETE ON audit_events
 FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
CREATE FUNCTION reject_audit_truncate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'audit is append only' USING ERRCODE='23514'; END $$;
CREATE TRIGGER immutable_audit_truncate BEFORE TRUNCATE ON audit_events
 FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_truncate();

-- A lista explícita evita copiar payloads, justificativas, login ou credenciais para a trilha.
CREATE FUNCTION audit_business_change() RETURNS trigger
 LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,public AS $$
DECLARE actor uuid; outcome text; verb text; rid uuid;
BEGIN
 actor:=nullif(current_setting('app.actor',true),'')::uuid;
 IF TG_TABLE_NAME='ledger_operations' THEN
   actor:=NEW.actor_id; outcome:='COMPLETED'; verb:=NEW.kind; rid:=NEW.id;
 ELSIF TG_TABLE_NAME='fraud_cases' THEN
   actor:=CASE WHEN NEW.status='PENDING' THEN NEW.actor_id ELSE NEW.decided_by END;
   outcome:=NEW.status; verb:='FRAUD'; rid:=NEW.id;
 ELSIF TG_TABLE_NAME='limit_requests' THEN
   actor:=coalesce(NEW.decided_by,NEW.requested_by); outcome:=NEW.status; verb:='LIMIT_REQUEST'; rid:=NEW.id;
 ELSIF TG_TABLE_NAME='transfer_schedules' THEN
   actor:=coalesce(actor,NEW.actor_id); outcome:=NEW.status; verb:='SCHEDULE'; rid:=NEW.id;
 ELSIF TG_TABLE_NAME='customer_accounts' THEN
   actor:=coalesce(actor,NEW.owner_id); outcome:=NEW.status; verb:='ACCOUNT'; rid:=NEW.id;
   IF TG_OP='UPDATE' AND (NEW.transfer_limit_per_operation IS DISTINCT FROM OLD.transfer_limit_per_operation
      OR NEW.transfer_limit_daily IS DISTINCT FROM OLD.transfer_limit_daily) THEN verb:='ACCOUNT_LIMITS'; outcome:='CHANGED'; END IF;
 ELSIF TG_TABLE_NAME='app_users' THEN
   actor:=coalesce(actor,NEW.id); outcome:=NEW.role||'_'||NEW.status; verb:='IDENTITY'; rid:=NEW.id;
 ELSE
   rid:=NEW.key; outcome:=CASE WHEN NEW.removed_at IS NULL THEN 'ACTIVE' ELSE 'REMOVED' END; verb:='PIX_KEY';
 END IF;
 INSERT INTO public.audit_events(actor_id,action,resource,resource_id,result,correlation_id,origin)
 VALUES(actor,verb,TG_TABLE_NAME,rid,outcome,
   coalesce(nullif(current_setting('app.correlation',true),'')::uuid,gen_random_uuid()),'BUSINESS');
 RETURN NEW;
END $$;
CREATE TRIGGER audit_operation AFTER INSERT ON ledger_operations FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_fraud AFTER INSERT OR UPDATE OF status ON fraud_cases FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_limit AFTER INSERT OR UPDATE OF status ON limit_requests FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_schedule AFTER INSERT OR UPDATE OF status ON transfer_schedules FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_account AFTER INSERT OR UPDATE OF status,transfer_limit_per_operation,transfer_limit_daily ON customer_accounts
 FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_identity AFTER INSERT OR UPDATE OF role,status ON app_users FOR EACH ROW EXECUTE FUNCTION audit_business_change();
CREATE TRIGGER audit_pix AFTER INSERT OR UPDATE OF removed_at ON pix_keys FOR EACH ROW EXECUTE FUNCTION audit_business_change();

-- Dados anteriores à implantação mantêm o instante original; correlação histórica não é recuperável.
INSERT INTO audit_events(actor_id,action,resource,resource_id,occurred_at,result,correlation_id,origin)
 SELECT actor_id,kind,'ledger_operations',id,created_at,'COMPLETED',gen_random_uuid(),'BACKFILL' FROM ledger_operations;
INSERT INTO audit_events(actor_id,action,resource,resource_id,occurred_at,result,correlation_id,origin)
 SELECT decided_by,'FRAUD','fraud_cases',id,decided_at,status,gen_random_uuid(),'BACKFILL' FROM fraud_cases WHERE status<>'PENDING';
INSERT INTO audit_events(actor_id,action,resource,resource_id,occurred_at,result,correlation_id,origin)
 SELECT decided_by,'LIMIT_REQUEST','limit_requests',id,decided_at,status,gen_random_uuid(),'BACKFILL' FROM limit_requests WHERE status<>'PENDING';

CREATE VIEW reconciliation_issues AS
 WITH totals AS (
   SELECT o.id FROM ledger_operations o
   JOIN customer_accounts a ON a.id=o.account_id
   LEFT JOIN customer_accounts d ON d.id=o.destination_account_id
   LEFT JOIN ledger_postings p ON p.operation_id=o.id
   GROUP BY o.id,a.ledger_account_id,d.ledger_account_id
   HAVING count(p.id)<>2
    OR coalesce(sum(p.amount) FILTER(WHERE p.side='DEBIT'),0)<>o.amount
    OR coalesce(sum(p.amount) FILTER(WHERE p.side='CREDIT'),0)<>o.amount
    OR count(*) FILTER(WHERE
      (o.kind='DEPOSIT' AND ((p.side='CREDIT' AND p.ledger_account_id=a.ledger_account_id)
       OR (p.side='DEBIT' AND p.ledger_account_id='00000000-0000-0000-0000-000000000001')))
      OR (o.kind='REVERSAL' AND ((p.side='DEBIT' AND p.ledger_account_id=a.ledger_account_id)
       OR (p.side='CREDIT' AND p.ledger_account_id='00000000-0000-0000-0000-000000000001')))
      OR (o.kind='TRANSFER' AND ((p.side='DEBIT' AND p.ledger_account_id=a.ledger_account_id)
       OR (p.side='CREDIT' AND p.ledger_account_id=d.ledger_account_id))))<>2
 ), balances AS (
   SELECT a.id,coalesce((SELECT sum(CASE WHEN p.side='CREDIT' THEN p.amount ELSE -p.amount END)
     FROM ledger_postings p WHERE p.ledger_account_id=a.ledger_account_id),0) AS book,
     coalesce((SELECT sum(f.amount) FROM fraud_cases f WHERE f.source_account_id=a.id AND f.status='PENDING'),0) AS reserved
   FROM customer_accounts a
 )
 SELECT 'LEDGER'::text AS kind,id AS resource_id FROM totals
 UNION ALL SELECT 'AVAILABLE_BALANCE',id FROM balances WHERE book<reserved
 UNION ALL SELECT 'FRAUD_LINK',f.id FROM fraud_cases f LEFT JOIN ledger_operations o ON o.id=f.operation_id
   WHERE f.status='APPROVED' AND (o.id IS NULL OR o.kind<>'TRANSFER' OR o.account_id<>f.source_account_id
     OR o.destination_account_id<>f.destination_account_id OR o.amount<>f.amount
     OR o.destination_key<>f.destination_key OR o.actor_id<>f.actor_id)
 UNION ALL SELECT 'SCHEDULE_LINK',s.id FROM transfer_schedules s LEFT JOIN ledger_operations o ON o.id=s.operation_id
   WHERE s.status='COMPLETED' AND (o.id IS NULL OR o.kind<>'TRANSFER' OR o.actor_id<>s.actor_id OR o.amount<>s.amount OR o.destination_key<>s.destination_key)
 UNION ALL SELECT 'SCHEDULE_REVIEW_LINK',s.id FROM transfer_schedules s LEFT JOIN fraud_cases f ON f.id=s.fraud_case_id
   WHERE s.status='REVIEW' AND (f.id IS NULL OR f.status<>'PENDING' OR f.actor_id<>s.actor_id OR f.amount<>s.amount OR f.destination_key<>s.destination_key)
 UNION ALL SELECT 'OUTBOX_LINK',o.id FROM ledger_operations o LEFT JOIN event_outbox e ON e.operation_id=o.id
   WHERE o.kind='TRANSFER' AND e.id IS NULL
 UNION ALL SELECT 'INBOX_LINK',c.event_id FROM consumed_events c LEFT JOIN event_outbox e ON e.id=c.event_id
   WHERE e.id IS NULL OR e.operation_id<>c.operation_id
 UNION ALL SELECT 'IDEMPOTENCY_LINK',i.request_key FROM financial_idempotency i LEFT JOIN ledger_operations o ON o.id=i.operation_id
   WHERE o.id IS NULL OR o.actor_id<>i.actor_id OR o.kind<>i.kind
 UNION ALL SELECT 'AUDIT_LINK',o.id FROM ledger_operations o WHERE NOT EXISTS
   (SELECT 1 FROM audit_events e WHERE e.resource='ledger_operations' AND e.resource_id=o.id AND e.result='COMPLETED');
CREATE TABLE reconciliation_runs (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), checked_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 issues bigint NOT NULL CHECK(issues>=0)
);

-- Grupo sem login e sem propriedade dos objetos. A senha do login é provisionada fora das migrations.
DO $$ BEGIN
 IF NOT EXISTS(SELECT FROM pg_roles WHERE rolname='fintech_runtime') THEN CREATE ROLE fintech_runtime NOLOGIN; END IF;
 IF EXISTS(SELECT FROM pg_roles WHERE rolname='fintech_app') THEN GRANT fintech_runtime TO fintech_app; END IF;
END $$;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO fintech_runtime;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO fintech_runtime;
GRANT INSERT ON app_users,ledger_accounts,customer_accounts,ledger_operations,ledger_postings,
 financial_idempotency,refresh_tokens,pix_keys,limit_requests,mfa_recovery_codes,transfer_schedules,
 event_outbox,consumed_events,event_failures,fraud_cases,audit_events,reconciliation_runs TO fintech_runtime;
GRANT UPDATE ON app_users,customer_accounts,financial_idempotency,refresh_tokens,pix_keys,
 limit_requests,transfer_schedules,event_outbox,fraud_cases TO fintech_runtime;
GRANT DELETE ON mfa_recovery_codes TO fintech_runtime;
