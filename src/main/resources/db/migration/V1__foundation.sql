CREATE TABLE app_users (
    id uuid PRIMARY KEY,
    login varchar(160) NOT NULL UNIQUE,
    password_hash varchar(255) NOT NULL,
    role varchar(20) NOT NULL CHECK (role IN ('CLIENTE', 'GERENTE', 'AUDITOR')),
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'BLOCKED')),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ledger_accounts (
    id uuid PRIMARY KEY,
    kind varchar(40) NOT NULL CHECK (kind IN ('CUSTOMER_LIABILITY', 'SIMULATED_CLEARING_ASSET')),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE customer_accounts (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES app_users(id),
    ledger_account_id uuid NOT NULL UNIQUE REFERENCES ledger_accounts(id),
    status varchar(20) NOT NULL CHECK (status IN ('ACTIVE', 'BLOCKED', 'CLOSED')),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_open_account_per_owner ON customer_accounts(owner_id) WHERE status <> 'CLOSED';
