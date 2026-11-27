#!/usr/bin/env bash
# Ambiente exclusivo. Preserva volumes e containers para diagnóstico; nunca usa down -v.
set -euo pipefail
cd "$(dirname "$0")/.."
export COMPOSE_PROJECT_NAME="${FINTECH_E2E_PROJECT:-fintech-e2e-local}"
[[ "$COMPOSE_PROJECT_NAME" == fintech-e2e-* ]] || { echo 'Use FINTECH_E2E_PROJECT=fintech-e2e-*'; exit 1; }
export FINTECH_E2E_PROJECT="$COMPOSE_PROJECT_NAME"
export COMPOSE_FILE=compose.yml:compose.e2e.yml
export COMPOSE_PROFILES=
export APP_DB_PASSWORD="${APP_DB_PASSWORD:-e2e_runtime_fictitious}"
export APP_JWT_SECRET_BASE64="${APP_JWT_SECRET_BASE64:-$(openssl rand -base64 32)}"
export APP_MFA_SECRET_BASE64="${APP_MFA_SECRET_BASE64:-$(openssl rand -base64 32)}"
# Para repetir no mesmo banco com MFA ativo, forneça as mesmas chaves. As contas novas são únicas.
trap 'docker compose stop > /dev/null' EXIT
docker compose up -d --build
ready=0
for ((i=0; i<90; i++)); do
  if curl --fail --silent http://127.0.0.1:18080/readyz | grep -q '"status":"UP"'; then ready=1; break; fi
  sleep 2
done
if [[ "$ready" != 1 ]]; then docker compose logs app; exit 1; fi
(
  cd web
  FINTECH_E2E_REAL=1 FINTECH_WEB_URL=http://127.0.0.1:18000 npm run test:e2e:real -- --workers=1
)
