# Fintech

Banco digital didático com valores fictícios e chaves Pix internas. Plano em [docs/plano-desenvolvimento.md](docs/plano-desenvolvimento.md).

## Executar localmente

Requer Java 25, Maven e Docker. Configure `APP_JWT_SECRET_BASE64` com uma chave aleatória de pelo menos 32 bytes codificada em Base64 (por exemplo, `openssl rand -base64 32`) e exporte-a no ambiente antes de iniciar a aplicação. Configure também `APP_MFA_SECRET_BASE64` com outra chave aleatória de pelo menos 32 bytes codificada em Base64. Configure também `APP_DB_PASSWORD`, usada pelo login PostgreSQL de execução separado da migração. Nunca versione essas chaves ou senhas. Para subir banco, API e frontend juntos, execute `docker compose up -d --build` e abra `http://localhost:8088`; a prontidão da API está em `http://localhost:8080/readyz`. Alternativamente, execute `docker compose up -d db redis kafka` e `mvn spring-boot:run` na máquina. Os probes da API são `/readyz` e `/livez`; o Actuator usa a porta de gestão 8081. Para usar um volume existente ou executar Java fora do Compose com credenciais separadas, siga o [guia da fase 7](docs/fase-7-auditoria-observabilidade-recuperacao.md#instalação-e-atualização). Execute `mvn verify` para testes com PostgreSQL, Kafka e Redis reais via Testcontainers.

A senha padrão do Compose é apenas para desenvolvimento local; defina `DB_PASSWORD` fora desse ambiente. Cadastro de clientes, login com JWT de 10 minutos, refresh token rotativo (7 dias), logout e abertura/consulta da própria conta estão implementados. A fase 1 foi concluída e validada na CI. Gerente e auditor podem consultar contas por ID; somente cliente abre conta e consulta sua própria conta. Usuários públicos são cadastrados exclusivamente como CLIENTE. O provisionamento de GERENTE e AUDITOR está descrito no [guia da fase 4](docs/fase-4-limites-seguranca-entrega.md). O logout revoga o refresh token; o access token emitido continua válido até expirar.

### Parar e iniciar novamente

Na raiz do projeto, com as mesmas variáveis de ambiente configuradas, pare todos os serviços sem remover containers ou volumes:

```sh
docker compose stop
```

Para iniciar novamente os containers existentes:

```sh
docker compose start
```

Os dados de contas, saldos e configurações são preservados. Após iniciar, acesse http://localhost:8088. Se alterou o código e precisa reconstruir as imagens, use `docker compose up -d --build`.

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

Limites iniciais: 1.000 BRL por transferência e 5.000 BRL por dia no fuso America/Sao_Paulo. Saldo e limites são verificados após bloquear ambas as contas em ordem global. A mesma chave com payload equivalente recupera a operação original; payload diferente recebe 409. Rejeições anteriores à criação de um caso ou à liquidação não consomem a chave. Casos antifraude preservam a chave e seu resultado, inclusive quando rejeitados ou expirados.

[Decisões, contratos e testes da fase 3](docs/fase-3-transferencias.md).

## Fase 4 — limites e segurança

Solicitações e decisões de limite, ativação TOTP, recuperação de acesso, imagem GHCR e ensaio de restauração estão descritos no [guia da fase 4](docs/fase-4-limites-seguranca-entrega.md).

## Fase 5 — agendamentos e eventos

[Agendamentos, execução idempotente, outbox e Kafka](docs/fase-5-agendamentos-eventos.md).

## Fase 6 — antifraude e análise manual

Transferências suspeitas retornam `AWAITING_REVIEW` e reservam saldo por até 30 minutos. O saldo distingue `amount`, `reserved` e `available`. Um gerente com permissão específica consulta e decide casos; rejeição ou expiração libera a reserva. Redis indisponível impede novas transferências com HTTP 503; retries de resultados persistidos continuam disponíveis.

[Regras, contratos HTTP, provisionamento, testes e jornada reproduzível](docs/fase-6-antifraude-analise.md).

## Fase 7 — auditoria, observabilidade e recuperação

A trilha append-only correlaciona movimentações, agendamentos, limites e decisões de fraude; somente AUDITOR consulta `/api/v1/admin/audit-events`. Reconciliação periódica sinaliza divergências sem alterar dados. A credencial `fintech_app` não pode modificar ou excluir ledger/auditoria.

`docker compose --profile observability up -d --build` acrescenta Prometheus (localhost:9090) e Grafana (localhost:3000), com métricas, 13 alertas e dashboard provisionado. O [guia da fase 7](docs/fase-7-auditoria-observabilidade-recuperacao.md) documenta permissões, limites da garantia, validações e o roteiro `scripts/verify-recovery.py` com interrupções, duplicação real no Kafka e restauração reconciliada.

### Documentação interativa da API

Com a aplicação em execução:

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI JSON: http://localhost:8080/v3/api-docs
- OpenAPI YAML: http://localhost:8080/v3/api-docs.yaml

A documentação usa springdoc-openapi 3.2.0 e descreve os endpoints `/api/v1/**`, incluindo
corpos, respostas, perfis, erros, correlação e idempotência. Consulte também a
[documentação do springdoc](https://springdoc.org/getting-started.html).

No Swagger, execute o cadastro em **Autenticação** e depois o login. Copie o `accessToken`
para **Authorize**, sem o prefixo `Bearer`. O cadastro cria somente `CLIENTE`; para abrir
uma conta, execute `POST /api/v1/accounts`. Funções de gerente/auditor e habilitação em
`fraud_reviewers` exigem o provisionamento já descrito nas fases correspondentes.

As chamadas de **Try it out** executam operações reais no ambiente configurado (com os
valores fictícios deste projeto). Depósitos, estornos e transferências exigem um UUID
no cabeçalho `Idempotency-Key`: repita a chave e o payload ao repetir a mesma operação;
dados diferentes com a mesma chave retornam `409`. A criação de agendamento gera sua
própria chave interna e não exige esse cabeçalho; repetir a criação gera outro agendamento.

A UI e os arquivos OpenAPI permitem consulta sem login; a API mantém as verificações de
JWT, perfil e titularidade. Para desabilitar a documentação, configure `API_DOCS_ENABLED=false`.
O Swagger não persiste a autorização entre sessões e não usa o validador externo.

## Frontend Angular

A primeira entrega está em [`web/`](web/README.md): cadastro, login com TOTP/código de recuperação opcional, sessão em memória com refresh rotativo, abertura/consulta de conta e saldos, com temas claro/escuro e layout responsivo. Também estão implementados extrato paginado, comprovantes e Pix interno com revisão, idempotência e consulta de casos antifraude. Também estão disponíveis agendamentos, solicitações de limite, ativação TOTP e ferramentas de gerente/auditor. O [plano do frontend](docs/plano-frontend.md) registra o escopo entregue; o [relatório de validação](docs/validacao-frontend.md) detalha a jornada integrada com a API real e os limites do aceite.

Com o backend em `localhost:8080`, execute `cd web`, `npm ci` e `npm start`. Abra `http://localhost:4200`. O proxy de desenvolvimento encaminha `/api` à API; o frontend não precisa de segredos. Recarregar a página encerra a sessão local e exige novo login.

Para validar a jornada completa em ambiente exclusivo, execute `bash scripts/verify-frontend.sh` após instalar as dependências e o Chromium em `web/`. O script constrói o frontend estático e a API no Compose, testa em desktop/celular e para os containers, preservando dados fictícios para diagnóstico. Consulte [web/README.md](web/README.md) para requisitos e portas. A CI executa essa jornada no job `frontend-real`.
