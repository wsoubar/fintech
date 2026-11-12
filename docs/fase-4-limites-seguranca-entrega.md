# Fase 4 — limites, TOTP e entrega

## Solicitações de limite

O cliente cria e acompanha solicitações em `POST /api/v1/accounts/me/limit-requests` e `GET /api/v1/accounts/me/limit-requests`. O corpo da criação aceita `{"perOperation":"2000.00","daily":"6000.00"}`. Cada conta pode ter uma solicitação pendente. É preciso aumentar pelo menos um limite, manter ou aumentar o outro e respeitar o limite diário como teto por operação.

Gerente e auditor consultam as últimas 100 solicitações em `GET /api/v1/admin/limit-requests`. Somente o gerente decide em `POST /api/v1/admin/limit-requests/{id}/decision`, com `{"approve":true,"reason":"Justificativa da decisão"}`. A aprovação atualiza os limites sob o mesmo bloqueio de conta usado nas transferências. Rejeições preservam os limites. A decisão registra autor, instante e justificativa. Uma nova decisão sobre a mesma solicitação retorna 409.

## TOTP e recuperação

1. Autentique-se e chame `POST /api/v1/auth/totp/start` com o access token e `{"password":"<senha atual>"}`.
2. Importe a URI `otpauth` no autenticador ou cadastre manualmente a chave Base32. A configuração pendente expira em dez minutos.
3. Chame `POST /api/v1/auth/totp/confirm` com o access token e `{"code":"123456"}`, usando o código atual do autenticador. Guarde os oito códigos de recuperação retornados uma única vez.
4. Em `POST /api/v1/auth/login`, envie também `factor` com o código TOTP ou um código de recuperação ainda não usado. A renovação por refresh token continua funcionando após um login válido com segundo fator.

O TOTP usa seis dígitos, janela de 30 segundos, tolerância de um intervalo em cada direção e rejeição de intervalos já aceitos. A aplicação cifra as chaves TOTP com AES-GCM e armazena somente hashes dos códigos de recuperação. Cada código de recuperação é aleatório e de uso único. Para trocar o autenticador, envie também o fator atual ou um código de recuperação em `/totp/start`. A confirmação invalida os códigos anteriores e revoga os refresh tokens. Access tokens já emitidos expiram em até dez minutos.

Cinco falhas de credenciais para uma conta ativa bloqueiam novas tentativas nessa conta por até 15 minutos a partir da primeira falha. O contador é compartilhado pelo login e pela configuração TOTP. A proteção tem escopo por conta. TOTP está disponível para os três papéis. OpenID Connect permanece opcional e foi adiado.

## Provisionar GERENTE e AUDITOR

O cadastro público cria somente CLIENTE. O operador registra a conta, confirma TOTP e provisiona o papel com uma sessão administrativa no PostgreSQL. No exemplo abaixo, ajuste login e papel. O comando exige a conta ativa com TOTP confirmado e ainda no papel CLIENTE.

```bash
docker compose exec -T db psql -X -v ON_ERROR_STOP=1 -U fintech -d fintech \
  -v login='operador@example.test' -v role='GERENTE' <<'SQL'
WITH promoted AS (
    UPDATE app_users SET role=:'role'
    WHERE login=lower(:'login') AND role='CLIENTE' AND status='ACTIVE'
      AND totp_secret IS NOT NULL AND :'role' IN ('GERENTE','AUDITOR')
    RETURNING id
), revoked AS (
    UPDATE refresh_tokens SET revoked_at=now()
    WHERE user_id IN (SELECT id FROM promoted) AND revoked_at IS NULL
)
SELECT count(*) AS contas_provisionadas FROM promoted;
SQL
```

Confira que o resultado é 1 e faça novo login com TOTP para obter o papel. As rotas de auditoria desta fase expõem dados de negócio em leitura.

## Imagem e restauração

Gere valores aleatórios distintos com `openssl rand -base64 32` para `APP_JWT_SECRET_BASE64` e `APP_MFA_SECRET_BASE64`. Preserve a chave MFA junto ao processo de recuperação, separada do dump. Ela é necessária para descriptografar os segredos TOTP de um banco restaurado.

A CI publica a imagem após os testes em pushes para main, usando o SHA do commit como tag em `ghcr.io/wsoubar/fintech`. Para usar a imagem publicada, configure `FINTECH_IMAGE=ghcr.io/wsoubar/fintech:<sha>`, os segredos e `DB_PASSWORD` no ambiente, autentique-se no registry se necessário e execute `docker compose pull app` seguido de `docker compose up -d --no-build`. O endpoint `/actuator/health/readiness` verifica a disponibilidade do banco. `/actuator/health/liveness` indica o estado do processo.

A CI executa `scripts/verify-restore.sh` em um ambiente descartável. O ensaio cria um depósito, gera um dump, restaura em outro banco e compara operações, partidas e totais. Para restaurar um backup real, use `pg_restore --exit-on-error` em um banco vazio e valide a reconciliação antes de apontar a aplicação para ele.
