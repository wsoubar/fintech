CREATE FUNCTION guard_financial_idempotency() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'idempotency record is append only' USING ERRCODE='23514';
    END IF;
    IF OLD.operation_id IS NOT NULL OR NEW.operation_id IS NULL
       OR NEW.actor_id <> OLD.actor_id OR NEW.kind <> OLD.kind
       OR NEW.request_key <> OLD.request_key OR NEW.payload_hash <> OLD.payload_hash THEN
        RAISE EXCEPTION 'completed idempotency record is immutable' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER protect_financial_idempotency
    BEFORE UPDATE OR DELETE ON financial_idempotency
    FOR EACH ROW EXECUTE FUNCTION guard_financial_idempotency();
