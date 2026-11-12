INSERT INTO ledger_accounts(id, kind)
VALUES ('00000000-0000-0000-0000-000000000001', 'SIMULATED_CLEARING_ASSET');

CREATE TABLE ledger_operations (
    id uuid PRIMARY KEY,
    kind varchar(20) NOT NULL CHECK (kind IN ('DEPOSIT','REVERSAL')),
    account_id uuid NOT NULL REFERENCES customer_accounts(id),
    actor_id uuid NOT NULL REFERENCES app_users(id),
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    reason varchar(500) NOT NULL CHECK (length(trim(reason)) > 0),
    reversal_of uuid UNIQUE REFERENCES ledger_operations(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((kind = 'REVERSAL') = (reversal_of IS NOT NULL))
);

CREATE TABLE ledger_postings (
    id uuid PRIMARY KEY,
    operation_id uuid NOT NULL REFERENCES ledger_operations(id),
    ledger_account_id uuid NOT NULL REFERENCES ledger_accounts(id),
    side varchar(6) NOT NULL CHECK (side IN ('DEBIT','CREDIT')),
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(operation_id, side)
);
CREATE INDEX ledger_postings_account_time_idx
    ON ledger_postings(ledger_account_id, created_at DESC, id DESC);

CREATE TABLE financial_idempotency (
    actor_id uuid NOT NULL REFERENCES app_users(id),
    kind varchar(20) NOT NULL,
    request_key uuid NOT NULL,
    payload_hash char(64) NOT NULL,
    operation_id uuid UNIQUE REFERENCES ledger_operations(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(actor_id, kind, request_key)
);

CREATE FUNCTION assert_ledger_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE op_id uuid; expected numeric(19,2); debits numeric; credits numeric; entries integer;
BEGIN
    IF TG_TABLE_NAME = 'ledger_operations' THEN op_id := NEW.id;
    ELSE op_id := NEW.operation_id;
    END IF;
    SELECT amount INTO expected FROM ledger_operations WHERE id = op_id;
    SELECT count(*),
           coalesce(sum(amount) FILTER (WHERE side = 'DEBIT'), 0),
           coalesce(sum(amount) FILTER (WHERE side = 'CREDIT'), 0)
      INTO entries, debits, credits FROM ledger_postings WHERE operation_id = op_id;
    IF entries <> 2 OR debits <> credits OR debits <> expected THEN
        RAISE EXCEPTION 'unbalanced ledger operation %', op_id USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER operation_balance AFTER INSERT ON ledger_operations
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_ledger_balance();
CREATE CONSTRAINT TRIGGER posting_balance AFTER INSERT ON ledger_postings
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_ledger_balance();

CREATE FUNCTION reject_ledger_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'ledger is append only' USING ERRCODE = '23514'; END $$;
CREATE TRIGGER immutable_operations BEFORE UPDATE OR DELETE ON ledger_operations
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();
CREATE TRIGGER immutable_postings BEFORE UPDATE OR DELETE ON ledger_postings
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

CREATE FUNCTION assert_idempotency_result() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (SELECT operation_id FROM financial_idempotency
        WHERE actor_id = NEW.actor_id AND kind = NEW.kind AND request_key = NEW.request_key) IS NULL THEN
        RAISE EXCEPTION 'incomplete financial idempotency result' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER idempotency_result AFTER INSERT ON financial_idempotency
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION assert_idempotency_result();
