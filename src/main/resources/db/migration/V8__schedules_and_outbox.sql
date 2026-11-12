
create table transfer_schedules (
 id uuid primary key, actor_id uuid not null references app_users(id),
 destination_key uuid not null, amount numeric(19,2) not null check(amount>0),
 description varchar(500) not null, due_at timestamptz not null,
 status varchar(20) not null default 'PENDING' check(status in ('PENDING','COMPLETED','FAILED','CANCELLED')),
 operation_id uuid references ledger_operations(id), failure varchar(500),
 created_at timestamptz not null default clock_timestamp(),
 updated_at timestamptz not null default clock_timestamp(),
 check ((status='COMPLETED')=(operation_id is not null))
);
create index schedules_due on transfer_schedules(due_at,id) where status='PENDING';
create table event_outbox (
 id uuid primary key, operation_id uuid not null unique references ledger_operations(id),
 payload text not null, created_at timestamptz not null default clock_timestamp(),
 published_at timestamptz, attempts integer not null default 0,
 next_attempt_at timestamptz not null default clock_timestamp(), last_error varchar(500)
);
create index outbox_pending on event_outbox(next_attempt_at) where published_at is null;
create function enqueue_transfer() returns trigger language plpgsql as $$
declare event_id uuid := gen_random_uuid();
begin
 if NEW.kind='TRANSFER' then
 insert into event_outbox(id,operation_id,payload) values(event_id,NEW.id,
 json_build_object('eventId',event_id,'type','TransferCompleted','version',1,
 'operationId',NEW.id,'sourceAccountId',NEW.account_id,
 'destinationAccountId',NEW.destination_account_id,'amount',NEW.amount,'occurredAt',NEW.created_at)::text);
 end if;
 return NEW;
end $$;
create trigger transfer_outbox after insert on ledger_operations for each row execute function enqueue_transfer();
create table consumed_events (
 event_id uuid primary key, operation_id uuid not null,
 payload text not null, consumed_at timestamptz not null default clock_timestamp()
);
create table event_failures (
 topic text not null, partition_id integer not null, offset_id bigint not null,
 payload text, error varchar(500) not null,
 created_at timestamptz not null default clock_timestamp(),
 primary key(topic,partition_id,offset_id)
);
