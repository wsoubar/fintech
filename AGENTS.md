# Instruções para agentes

## Branches Git

- Crie uma nova branch somente quando o usuário solicitar explicitamente a criação de uma branch.
- Pedidos de commit, push ou pull request não autorizam, por si só, criar uma branch.
- Se considerar necessária uma nova branch, explique o motivo, pergunte ao usuário e aguarde autorização explícita antes de criá-la.
- Sem essa autorização, permaneça na branch atual.

## Comunicação e autonomia

- Use português do Brasil nas conversas e na documentação criada para o projeto. Preserve comandos, caminhos, identificadores e mensagens de erro na grafia original.
- Inspecione o código antes de alterar arquivos. Faça mudanças pequenas e relacionadas ao pedido, preservando trabalho preexistente do usuário.
- Pedidos de orientação, como “como parar a aplicação”, pedem explicação e comandos; não execute operações no ambiente sem uma solicitação clara de execução.
- Não faça commit, push, merge ou publicação sem autorização do usuário para a operação. Inclua no commit somente arquivos relacionados à tarefa.
- Antes de remover aplicações, ferramentas ou arquivos/diretórios associados, apresente caminhos e efeitos e aguarde autorização explícita posterior no chat. Não use remoção de volumes como limpeza automática.

## Contexto do projeto

Banco digital didático para estudo, com valores fictícios e Pix exclusivamente interno. O cadastro público cria CLIENTE; abertura de conta é uma etapa separada. GERENTE realiza depósitos fictícios, estornos e decisões; AUDITOR consulta informações sem ações financeiras de escrita. Análise antifraude exige também habilitação em `fraud_reviewers`.

O usuário estuda o funcionamento de cada parte. Ao explicar funcionalidades, conecte a jornada da interface às requisições HTTP, regras de negócio, persistência e testes. Registre material de estudo em `docs/estudos/`, distinguindo conteúdo já elaborado de capítulos ainda planejados.

## Estrutura e tecnologias

- `src/main/java/br/com/wsoubar/fintech/`: backend Java 25 e Spring Boot 4.1.2, organizado por domínio (`identity`, `accounts`, `ledger`, `transfers`, `limits`, `fraud`, `scheduling`, `events`, `operations`, `security`). Usa JDBC e Spring Security.
- `src/main/resources/db/migration/`: migrations Flyway do PostgreSQL. Leia as migrations e restrições existentes antes de alterar persistência; acrescente novas migrations em vez de reescrever migrations já aplicadas.
- `src/test/`: testes Java, incluindo integrações com Testcontainers.
- `web/`: Angular 22 e TypeScript; componentes standalone, rotas lazy, Signals, Signal Forms e HttpClient. `src/app/core/` concentra serviços compartilhados, `features/` contém as jornadas e `shared/` contém componentes reutilizados.
- `web/e2e/`: Playwright com suíte HTTP simulada e suíte integrada real. Testes unitários Angular usam Vitest/TestBed.
- `compose.yml`, `Dockerfile`, `web/Dockerfile` e `web/nginx.conf`: execução local e entrega estática com proxy de mesma origem.
- `compose.e2e.yml` e `scripts/verify-frontend.sh`: ambiente exclusivo da jornada integrada.
- `ops/`: configuração PostgreSQL, Prometheus e Grafana. `scripts/`: verificações operacionais, antifraude e recuperação.
- `.github/workflows/ci.yml`: gates frontend, jornada integrada real e testes/entrega backend. Não enfraqueça os gates para contornar falhas.

## Convenções de implementação

- Preserve os padrões do domínio e as decisões documentadas. Não adicione dependências, abstrações ou refatorações sem necessidade concreta.
- Para trabalho Angular, consulte a skill local `.agents/skills/angular-developer/SKILL.md`. Use o Angular CLI ao gerar componentes e serviços.
- Mantenha frontend e documentação em português do Brasil, temas claro/escuro e comportamento responsivo. Considere teclado, foco, labels e contraste.
- Valores monetários atravessam a API como strings decimais. No backend use `Money`/`BigDecimal`; no frontend reutilize os helpers existentes, sem cálculos monetários em ponto flutuante.
- Preserve transações, partidas contábeis, restrições do banco e idempotência das operações financeiras. Não repita escritas automaticamente após falha de rede; conserve a mesma chave e corpo quando o contrato admitir reenvio idempotente.
- A criação de agendamento não oferece idempotência na API. Não suponha que bloquear clique duplicado resolva uma resposta perdida.
- Tokens ficam somente em memória no frontend. Não coloque tokens ou segredos em URLs, logs, localStorage ou sessionStorage. Guards orientam a navegação; o backend deve autorizar as ações.

## Execução local

Consulte primeiro `README.md` e `web/README.md`. Os comandos Compose abaixo são executados na raiz, com `APP_DB_PASSWORD`, `APP_JWT_SECRET_BASE64` e `APP_MFA_SECRET_BASE64` configuradas privadamente:

```sh
docker compose up -d --build
# Parar preservando containers e dados:
docker compose stop
# Iniciar novamente os containers existentes:
docker compose start
```

O frontend do Compose fica em `http://localhost:8088`, a API em `http://localhost:8080` e a prontidão em `/readyz`. O Nginx encaminha `/api/` para Spring e fornece fallback das rotas Angular.

Para desenvolvimento do frontend, em `web/`, use `npm ci` e `npm start`; a interface fica em `http://localhost:4200`, com proxy para a API local. A CI usa Node 24.15.0; confira `web/package.json` e o lockfile antes de alterar versões. Java/Maven locais são necessários para executar o backend fora do Docker ou rodar seus testes diretamente.

## Validação

Execute verificações proporcionais à alteração. Mudanças apenas documentais pedem revisão do conteúdo, dos links locais e `git diff --check`, sem necessidade de subir serviços.

Backend, na raiz, com Java 25, Maven e Docker disponíveis:

```sh
mvn -B verify
```

Frontend, em `web/`:

```sh
npm run typecheck
npm run check:format
npm test -- --watch=false
npm run build
npm run test:e2e
```

Instale o Chromium com `npx playwright install chromium` quando necessário. A suíte `test:e2e` usa HTTP simulado: ela não comprova consistência com a API ou o banco reais.

Para a jornada integrada, após instalar dependências e Chromium em `web/`, execute na raiz:

```sh
bash scripts/verify-frontend.sh
```

O script usa o projeto `fintech-e2e-local`, frontend em `18000`, API em `18080` e banco/Redis/Kafka sem portas publicadas. Provisiona dados fictícios e papéis administrativos exclusivamente no ambiente isolado. Para os containers ao terminar, preservando volumes. Não execute scripts de provisionamento, fraude ou recuperação contra produção ou banco compartilhado.

Ao concluir alterações, revise o diff e informe o que foi alterado, quais verificações passaram e quais não foram executadas. Diferencie testes com mocks, integração real, inspeção visual e aceite humano. Não declare acessibilidade completa ou integração validada apenas por build ou testes simulados.

## Segredos e dados locais

- `.env` e `/totp-fintech.txt` são ignorados pelo Git. Preserve-os localmente e não leia nem exponha seu conteúdo sem necessidade para a tarefa. Nunca os inclua em commits.
- Não versione senhas, tokens, chaves JWT/MFA, segredos TOTP, códigos de recuperação ou dados pessoais reais.
- Preserve as credenciais configuradas entre reinicializações: alterar uma variável não troca automaticamente a senha de um banco existente; trocar a chave JWT invalida tokens anteriores; perder a chave MFA impede descriptografar segredos TOTP armazenados.
- Traces Playwright de falhas podem conter credenciais temporárias dos usuários fictícios. Não versione esses artefatos.

## Documentação de referência

- `README.md` e `web/README.md`: execução, comandos e limites funcionais.
- `docs/plano-desenvolvimento.md` e `docs/plano-frontend.md`: escopo e decisões.
- `docs/validacao-frontend.md`: evidências, reprodução dos testes e limitações do aceite.
- `docs/fase-4-limites-seguranca-entrega.md`: limites, TOTP e provisionamento administrativo.
- `docs/fase-7-auditoria-observabilidade-recuperacao.md`: operação e recuperação.
- `docs/estudos/README.md`: roteiro de estudo por jornada.
