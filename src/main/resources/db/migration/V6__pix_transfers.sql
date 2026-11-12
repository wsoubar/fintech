ALTER TABLE customer_accounts
    ADD COLUMN transfer_limit_per_operation numeric(19,2) NOT NULL DEFAULT 1000.00
        CHECK (transfer_limit_per_operation >= 0),
    ADD COLUMN transfer_limit_daily numeric(19,2) NOT NULL DEFAULT 5000.00
        CHECK (transfer_limit_daily >= 0);

CREATE TABLE pix_keys (
    key uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES customer_accounts(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    removed_at timestamptz
);
CREATE UNIQUE INDEX one_active_pix_key_per_account ON pix_keys(account_id)
    WHERE removed_at IS NULL;

CREATE FUNCTION protect_pix_key_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP='DELETE' THEN
        RAISE EXCEPTION 'pix keys must not be reused' USING ERRCODE='23514';
    END IF;
    IF NEW.key IS DISTINCT FROM OLD.key OR NEW.account_id IS DISTINCT FROM OLD.account_id
       OR NEW.created_at IS DISTINCT FROM OLD.created_at
       OR (OLD.removed_at IS NOT NULL AND NEW.removed_at IS DISTINCT FROM OLD.removed_at) THEN
        RAISE EXCEPTION 'pix key identity is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER immutable_pix_key_identity BEFORE UPDATE OR DELETE ON pix_keys
    FOR EACH ROW EXECUTE FUNCTION protect_pix_key_identity();

ALTER TABLE ledger_operations DROP CONSTRAINT ledger_operations_kind_check;
ALTER TABLE ledger_operations
    ADD CONSTRAINT ledger_operations_kind_check CHECK (kind IN ('DEPOSIT','REVERSAL','TRANSFER')),
    ADD COLUMN destination_account_id uuid REFERENCES customer_accounts(id),
    ADD COLUMN destination_key uuid REFERENCES pix_keys(key),
    ADD CONSTRAINT transfer_destination CHECK (
        (kind='TRANSFER' AND destination_account_id IS NOT NULL AND destination_key IS NOT NULL
            AND destination_account_id<>account_id)
        OR (kind<>'TRANSFER' AND destination_account_id IS NULL AND destination_key IS NULL)
    );
CREATE INDEX outgoing_transfers_by_day ON ledger_operations(account_id,created_at)
    WHERE kind='TRANSFER';

CREATE OR REPLACE FUNCTION assert_ledger_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE op_id uuid; expected numeric(19,2); debits numeric; credits numeric;
        entries integer; matched integer; kind_name varchar; customer_ledger uuid;
        destination_ledger uuid; owner_id uuid; actor uuid; destination_id uuid; key_account uuid;
        clearing uuid := '00000000-0000-0000-0000-000000000001';
BEGIN
    IF TG_TABLE_NAME='ledger_operations' THEN op_id := NEW.id;
    ELSE op_id := NEW.operation_id;
    END IF;
    SELECT o.amount,o.kind,a.ledger_account_id,d.ledger_account_id,a.owner_id,o.actor_id,
           o.destination_account_id,k.account_id
      INTO expected,kind_name,customer_ledger,destination_ledger,owner_id,actor,destination_id,key_account
      FROM ledger_operations o
      JOIN customer_accounts a ON a.id=o.account_id
      LEFT JOIN customer_accounts d ON d.id=o.destination_account_id
      LEFT JOIN pix_keys k ON k.key=o.destination_key
      WHERE o.id=op_id;
    IF kind_name='TRANSFER' AND
       (actor IS DISTINCT FROM owner_id OR key_account IS DISTINCT FROM destination_id) THEN
        RAISE EXCEPTION 'invalid transfer owner or key' USING ERRCODE='23514';
    END IF;
    SELECT count(*),
           coalesce(sum(amount) FILTER (WHERE side='DEBIT'),0),
           coalesce(sum(amount) FILTER (WHERE side='CREDIT'),0),
           count(*) FILTER (WHERE
               (kind_name='DEPOSIT' AND
                   ((side='DEBIT' AND ledger_account_id=clearing) OR
                    (side='CREDIT' AND ledger_account_id=customer_ledger)))
               OR (kind_name='REVERSAL' AND
                   ((side='DEBIT' AND ledger_account_id=customer_ledger) OR
                    (side='CREDIT' AND ledger_account_id=clearing)))
               OR (kind_name='TRANSFER' AND
                   ((side='DEBIT' AND ledger_account_id=customer_ledger) OR
                    (side='CREDIT' AND ledger_account_id=destination_ledger))))
      INTO entries,debits,credits,matched
      FROM ledger_postings WHERE operation_id=op_id;
    IF entries<>2 OR matched<>2 OR debits<>credits OR debits<>expected THEN
        RAISE EXCEPTION 'invalid ledger operation %',op_id USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
