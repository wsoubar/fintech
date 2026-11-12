#!/bin/sh
set -eu
# Executado pelo entrypoint do PostgreSQL somente no primeiro boot do volume.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
\getenv runtime_password APP_DB_PASSWORD
CREATE ROLE fintech_runtime NOLOGIN;
CREATE ROLE fintech_app LOGIN PASSWORD :'runtime_password';
GRANT fintech_runtime TO fintech_app;
SQL
