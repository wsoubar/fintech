# Fintech

Banco digital didático com valores fictícios e chaves Pix internas. Plano em [docs/plano-desenvolvimento.md](docs/plano-desenvolvimento.md).

## Executar localmente

Requer Java 25, Maven e Docker. Configure `APP_JWT_SECRET_BASE64` com uma chave aleatória de pelo menos 32 bytes codificada em Base64 (por exemplo, `openssl rand -base64 32`) e exporte-a no ambiente antes de iniciar a aplicação. Configure também `APP_MFA_SECRET_BASE64` com outra chave aleatória de pelo menos 32 bytes codificada em Base64. Nunca versione essas chaves. Para subir banco e API juntos, execute `docker compose up -d --build` e consulte `http://localhost:8080/actuator/health`. Alternativamente, execute `docker compose up -d db` e `mvn spring-boot:run` na máquina. O Actuator responde em `/actuator/health`. Execute `mvn verify` para testes com PostgreSQL via Testcontainers.

A senha padrão do Compose é apenas para desenvolvimento local; defina `DB_PASSWORD` fora desse ambiente. Cadastro de clientes, login com JWT de 10 minutos, refresh token rotativo (7 dias), logout e abertura/consulta da própria conta estão implementados. A fase 1 foi concluída e validada na CI. Gerente e auditor podem consultar contas por ID; somente cliente abre conta e consulta sua própria conta. Usuários públicos são cadastrados exclusivamente como CLIENTE. O provisionamento de GERENTE e AUDITOR está descrito no [guia da fase 4](docs/fase-4-limites-seguranca-entrega.md). O logout revoga o refresh token; o access token emitido continua válido até expirar.

## Fase 2 — dinheiro fictício

Um GERENTE pode criar depósitos fictícios em `POST /api/v1/admin/simulated-deposits` com `Idempotency-Key` UUID, `accountId`, `amount` (string decimal) e `reason`. Estorno integral: `POST /api/v1/admin/deposits/{id}/reversal`, com a mesma chave no cabeçalho e `reason` no corpo. O cliente consulta `GET /api/v1/accounts/me/balance` e `GET /api/v1/accounts/me/statement?page=0&size=20`; o titular ou papéis autorizados consultam `GET /api/v1/operations/{id}`.

Todo depósito e estorno gera débito e crédito de igual valor. Uma migration rejeita no commit operações incompletas, desbalanceadas ou com contrapartida incorreta. O extrato usa os lançamentos contábeis como fonte de verdade. Transferências entre clientes estão implementadas na fase 3.

## Fase 3 — Pix interno

Crie a chave aleatória da própria conta com `POST /api/v1/pix-keys` e liste-a em `GET /api/v1/pix-keys/me`. Uma conta tem uma chave ativa; repetir a criação devolve a mesma chave. Resolva o destinatário em `GET /api/v1/pix-keys/{key}`.

Transfira com `POST /api/v1/transfers`, cabeçalho `Idempotency-Key` UUID e corpo:

```json
{"destinationKey":"550e8400-e29b-41d4-a716-446655440000","amount":"25.00","description":"Teste"}
```

A origem vem do usuário autenticado. Em `GET /api/v1/transfers/{id}`, origem e destino consultam o mesmo comprovante; terceiros recebem 404. O extrato de cada cliente mostra seu débito ou crédito.

Limites iniciais: 1.000 BRL por transferência e 5.000 BRL por dia no fuso America/Sao_Paulo. Saldo e limites são verificados após bloquear ambas as contas em ordem global. A mesma chave com payload equivalente recupera a operação original; payload diferente recebe 409. Rejeições antes do commit não consomem a chave.

[Decisões, contratos e testes da fase 3](docs/fase-3-transferencias.md).

## Fase 4 — limites e segurança

Solicitações e decisões de limite, ativação TOTP, recuperação de acesso, imagem GHCR e ensaio de restauração estão descritos no [guia da fase 4](docs/fase-4-limites-seguranca-entrega.md).
