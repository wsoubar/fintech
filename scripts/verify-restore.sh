#!/usr/bin/env bash
set -euo pipefail
umask 077
backup=$(mktemp)
trap 'rm -f "$backup"' EXIT

db() { docker compose exec -T db "$@"; }
db psql -X -v ON_ERROR_STOP=1 -U fintech -d fintech <<'SQL'
BEGIN;
INSERT INTO app_users(id,login,password_hash,role,status) VALUES
 ('10000000-0000-0000-0000-000000000001','restore-client@example.test','fixture','CLIENTE','ACTIVE'),
 ('10000000-0000-0000-0000-000000000002','restore-manager@example.test','fixture','GERENTE','ACTIVE');
INSERT INTO ledger_accounts(id,kind)
 VALUES ('20000000-0000-0000-0000-000000000001','CUSTOMER_LIABILITY');
INSERT INTO customer_accounts(id,owner_id,ledger_account_id,status) VALUES
 ('30000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001',
  '20000000-0000-0000-0000-000000000001','ACTIVE');
INSERT INTO ledger_operations(id,kind,account_id,actor_id,amount,reason) VALUES
 ('40000000-0000-0000-0000-000000000001','DEPOSIT','30000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000002',50,'Restore fixture');
INSERT INTO ledger_postings(id,operation_id,ledger_account_id,side,amount) VALUES
 ('50000000-0000-0000-0000-000000000001','40000000-0000-0000-0000-000000000001',
  '00000000-0000-0000-0000-000000000001','DEBIT',50),
 ('50000000-0000-0000-0000-000000000002','40000000-0000-0000-0000-000000000001',
  '20000000-0000-0000-0000-000000000001','CREDIT',50);
COMMIT;
SQL
db pg_dump -U fintech -Fc fintech > "$backup"
db createdb -U fintech fintech_restore
db pg_restore --exit-on-error -U fintech -d fintech_restore < "$backup"

reconcile() {
  db psql -X -v ON_ERROR_STOP=1 -At -U fintech -d "$1" <<'SQL'
SELECT
 (SELECT count(*) FROM ledger_operations),
 (SELECT count(*) FROM ledger_postings),
 (SELECT sum(amount) FROM ledger_postings WHERE side='CREDIT'),
 (SELECT sum(CASE WHEN side='CREDIT' THEN amount ELSE -amount END) FROM ledger_postings);
SQL
}
original=$(reconcile fintech)
restored=$(reconcile fintech_restore)
test "$original" = '1|2|50.00|0.00'
test "$restored" = "$original"
echo "Restauração reconciliada: 1 operação, 2 lançamentos, R$ 50,00 e diferença zero."
