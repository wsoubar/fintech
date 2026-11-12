create table fraud_reviewers (
 user_id uuid primary key references app_users(id)
);
create table fraud_cases (
 id uuid primary key, actor_id uuid not null references app_users(id),
 request_key uuid not null, payload_hash varchar(64) not null,
 source_account_id uuid not null references customer_accounts(id),
 destination_account_id uuid not null references customer_accounts(id),
 destination_key uuid not null, amount numeric(19,2) not null check(amount>0),
 description varchar(500) not null, rules varchar(500) not null,
 status varchar(20) not null default 'PENDING' check(status in ('PENDING','APPROVED','REJECTED','EXPIRED')),
 created_at timestamptz not null default clock_timestamp(),
 expires_at timestamptz not null default clock_timestamp()+interval '30 minutes',
 operation_id uuid unique references ledger_operations(id),
 decided_by uuid references app_users(id), decided_at timestamptz, decision_reason varchar(500),
 unique(actor_id,request_key),
 check ((status='APPROVED')=(operation_id is not null)),
 check ((status='PENDING')=(decided_at is null)),
 check (status='PENDING' or (length(trim(decision_reason))>0 and (status='EXPIRED' or decided_by is not null)))
);
create index fraud_pending_source on fraud_cases(source_account_id) where status='PENDING';
create index fraud_expiration on fraud_cases(expires_at) where status='PENDING';
alter table transfer_schedules drop constraint transfer_schedules_status_check;
alter table transfer_schedules add check(status in ('PENDING','REVIEW','COMPLETED','FAILED','CANCELLED'));
alter table transfer_schedules add column fraud_case_id uuid references fraud_cases(id);
