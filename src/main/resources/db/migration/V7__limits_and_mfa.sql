CREATE TABLE limit_requests (
    id uuid PRIMARY KEY,
    account_id uuid NOT NULL REFERENCES customer_accounts(id),
    requested_by uuid NOT NULL REFERENCES app_users(id),
    per_operation numeric(19,2) NOT NULL CHECK (per_operation > 0),
    daily numeric(19,2) NOT NULL CHECK (daily >= per_operation),
    status varchar(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    decided_by uuid REFERENCES app_users(id),
    decided_at timestamptz,
    decision_reason varchar(500),
    CHECK (
        (status='PENDING' AND decided_by IS NULL AND decided_at IS NULL AND decision_reason IS NULL)
        OR (status<>'PENDING' AND decided_by IS NOT NULL AND decided_at IS NOT NULL AND decision_reason IS NOT NULL)
    )
);
CREATE UNIQUE INDEX one_pending_limit_request ON limit_requests(account_id) WHERE status='PENDING';

ALTER TABLE app_users
    ADD COLUMN login_failures integer NOT NULL DEFAULT 0,
    ADD COLUMN login_window timestamptz,
    ADD COLUMN totp_secret text,
    ADD COLUMN totp_pending text,
    ADD COLUMN totp_pending_until timestamptz,
    ADD COLUMN totp_last_step bigint;

CREATE TABLE mfa_recovery_codes (
    user_id uuid NOT NULL REFERENCES app_users(id),
    code_hash char(64) NOT NULL,
    PRIMARY KEY(user_id, code_hash)
);
