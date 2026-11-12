CREATE OR REPLACE FUNCTION assert_ledger_balance() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE op_id uuid; expected numeric(19,2); debits numeric; credits numeric;
        entries integer; matched integer; kind_name varchar; customer_ledger uuid;
        clearing uuid := '00000000-0000-0000-0000-000000000001';
BEGIN
    IF TG_TABLE_NAME = 'ledger_operations' THEN op_id := NEW.id;
    ELSE op_id := NEW.operation_id;
    END IF;
    SELECT o.amount,o.kind,a.ledger_account_id
      INTO expected,kind_name,customer_ledger
      FROM ledger_operations o JOIN customer_accounts a ON a.id=o.account_id
      WHERE o.id=op_id;
    SELECT count(*),
           coalesce(sum(amount) FILTER (WHERE side='DEBIT'),0),
           coalesce(sum(amount) FILTER (WHERE side='CREDIT'),0),
           count(*) FILTER (WHERE
               (kind_name='DEPOSIT' AND
                   ((side='DEBIT' AND ledger_account_id=clearing) OR
                    (side='CREDIT' AND ledger_account_id=customer_ledger)))
               OR
               (kind_name='REVERSAL' AND
                   ((side='DEBIT' AND ledger_account_id=customer_ledger) OR
                    (side='CREDIT' AND ledger_account_id=clearing))))
      INTO entries,debits,credits,matched
      FROM ledger_postings WHERE operation_id=op_id;
    IF entries<>2 OR matched<>2 OR debits<>credits OR debits<>expected THEN
        RAISE EXCEPTION 'invalid ledger operation %',op_id USING ERRCODE='23514';
    END IF;
    RETURN NULL;
END $$;
