# Plano de desenvolvimento — banco digital com Pix simulado

## Objetivo e escopo

Construir uma API de banco digital **didático**, em Java 25 e Spring Boot, para praticar consistência de dados, segurança, concorrência, mensageria e operação. Todo dinheiro é fictício. As chaves Pix resolvem apenas contas internas; não há integração com o arranjo Pix real nem promessa de conformidade regulatória.

A primeira entrega relevante é: cadastro, conta, depósito simulado, saldo, extrato e transferência interna com garantias comprovadas sob concorrência e repetição de requisições. A interface web pode vir depois de estabilizados os contratos da API.

## Diretrizes de arquitetura

- Monólito modular, inicialmente com módulos de identidade, contas, ledger, transferências e auditoria. Manter limites claros entre módulos; não introduzir microserviços só para exercitar ferramentas.
- PostgreSQL é a fonte da verdade para movimentações, limites, agendamentos e decisões persistentes. Usar Flyway para toda alteração de esquema.
- Ledger de partidas dobradas: cada operação contabilizada tem débitos e créditos de mesmo total. Lançamentos contabilizados são append-only; estornos criam lançamentos compensatórios.
- Saldo contábil é calculado a partir dos lançamentos. Se uma projeção de saldo for necessária por desempenho, atualizá-la na mesma transação e reconciliá-la periodicamente.
- Usar `NUMERIC` no banco e `BigDecimal` no Java, com escala e arredondamento explícitos. Records servem para DTOs e value objects (`Money`, `ChavePix`); entidades JPA são classes.
- Operações financeiras, incluindo depósito e estorno, exigem chave de idempotência. Validação, operação, lançamentos e resultado persistido devem ocorrer na mesma transação de banco; transferências também validam saldo disponível e limites.
- Redis auxilia contadores e rate limiting; Kafka distribui eventos após commit via outbox. Nenhum deles determina o saldo.
- Operações privilegiadas e mudanças de estado deixam trilha de auditoria desde o início.

## Regras que nunca podem ser violadas

1. O total de débitos é igual ao total de créditos de cada operação contabilizada.
2. Uma operação financeira grava todos os efeitos necessários ou nenhum.
3. Uma conta não gasta mais que o saldo disponível, consideradas reservas e limites.
4. A repetição da mesma requisição idempotente não movimenta dinheiro outra vez.
5. Lançamentos contabilizados não são alterados nem excluídos pela aplicação.
6. Um cliente não consulta nem opera a conta de outro sem permissão específica.
7. Toda movimentação e toda decisão de gerente têm origem, instante e identificador rastreáveis.

Uma `CHECK` simples não garante balanceamento entre várias linhas. A implementação deverá definir um caminho controlado de contabilização e uma validação no banco, por exemplo uma constraint trigger diferida, e demonstrar essa garantia em teste.

## Acompanhamento

| Fase | Situação | Evidência |
| --- | --- | --- |
| 0 — Contratos e modelo | Concluída em 11/11/2026 | [Domínio e contratos](fase-0-dominio-contratos.md); revisão de seções, rotas e sinais contábeis. |
| 1 — Fundação, identidade e conta | Concluída em 12/11/2026 | Cadastro, BCrypt, JWT de 10 min, refresh rotativo com hash e revogação da família, logout, abertura/consulta de conta, permissões CLIENTE/GERENTE/AUDITOR e erros HTTP. [CI 43147141794](https://github.com/wsoubar/fintech/actions/runs/43147141794): três testes de integração com PostgreSQL real, jornada HTTP de dois clientes, matriz de permissões, Flyway e smoke test da API via Compose. |
| 2 — Ledger, depósito e extrato | Concluída em 12/11/2026 | Migrations V3–V5 com operações e lançamentos imutáveis, balanceamento, contrapartida e proteção da idempotência validados no commit; depósito e estorno idempotentes, saldo derivado, extrato e comprovante. [CI 43148836857 (tentativa 2)](https://github.com/wsoubar/fintech/actions/runs/43148836857/attempts/2): PostgreSQL real, retries e concorrência da mesma chave, rollback de lançamentos incorretos, Compose. |
| 3 — Chave Pix interna, transferência e concorrência | Concluída em 12/11/2026 | Chaves UUID internas, transferência atômica, idempotência compartilhada, locks ordenados, limites por operação/dia e retries limitados. [CI 43249706535](https://github.com/wsoubar/fintech/actions/runs/43249706535): 25 testes sem falhas (20 de transferências), PostgreSQL real, concorrência, rollback e smoke test Compose. [Contratos e decisões](fase-3-transferencias.md). |
| 4 — Limites, segurança avançada e entrega | Concluída em 12/11/2026 | Aprovação de limites, TOTP, recuperação, limitação de tentativas por conta e provisionamento de papéis. [CI 43251975371](https://github.com/wsoubar/fintech/actions/runs/43251975371) com 29 testes, Compose, restauração reconciliada e imagem GHCR `b39247ec9ab7af2fb6e082b8d05c9af3fac140e8`. [Contratos e operação](fase-4-limites-seguranca-entrega.md). |
| 5 — Agendamentos e eventos | Concluída localmente em 12/11/2026 | Agendamentos, execução com lock e idempotência existente, cancelamento, migration V8, outbox e Kafka. Gate local `mvn -q verify`: 40 testes, zero falhas/erros/ignorados, PostgreSQL e Kafka reais via Testcontainers; disputa entre workers, cancelamento concorrente, rollback, broker indisponível, duplicatas e retry do consumidor. [Contratos, validação e limites operacionais](fase-5-agendamentos-eventos.md). CI remota ainda não executada nesta entrega. |
| 6 — Antifraude e análise manual | Concluída localmente em 12/11/2026 | Migration V9, regras preventivas, contadores Redis, reserva atômica e análise por gerente com permissão específica; aprovação, rejeição e expiração persistidas. `mvn -q verify`: 65 testes, zero falhas/erros/ignorados, PostgreSQL/Kafka/Redis reais. Build e instalação limpa Compose, jornada HTTP e seis eventos consumidos no Kafka validados. [Contratos, testes e operação](fase-6-antifraude-analise.md). CI remota/publicação não executadas. |
| 7 — Auditoria, observabilidade e recuperação | Concluída localmente em 12/11/2026 | V10, auditoria transacional append-only/correlação, credencial runtime restrita, reconciliação periódica, Prometheus e Grafana. `mvn -q verify`: 74 testes sem falhas/erros/ignorados com PostgreSQL/Kafka/Redis reais; dois deadlocks observados, corrupção detectada e rollback por falha de auditoria. Instalação limpa, jornada HTTP, 13 alertas testados, alerta real da outbox, SIGKILL/reinício sem broker, duplicata Kafka e restauração de 18 tabelas com hashes idênticos, reconciliação zero e replay HTTP no banco restaurado. [Contratos, evidências e limites operacionais](fase-7-auditoria-observabilidade-recuperacao.md). CI remota/publicação não executadas. |

Atualizar esta tabela ao concluir cada fase, com referência ao código, testes e validações executados. A fase 0 é uma definição de domínio; seus invariantes serão comprovados automaticamente nas fases de implementação.

## Fases e critérios de conclusão

### Fase 0 — Contratos e modelo

Definir uma conta por cliente, moeda BRL, ausência de cheque especial, valores positivos com duas casas decimais, contas ativas e destinatário distinto. Definir quem pode criar depósitos fictícios, saldo contábil versus saldo disponível, reservas e sinais contábeis da contrapartida do sistema. Especificar normalização e unicidade das chaves internas, limites por operação e período, estados de transferência, cancelamento, falha e estorno. Desenhar tabelas e relações, estados, códigos de erro e contratos iniciais da API. Registrar decisões curtas em `docs/` quando houver alternativa relevante.

**Concluída quando:** invariantes, modelo de dados, fluxo da transferência e decisões de concorrência e idempotência puderem ser revisados antes do código financeiro.

### Fase 1 — Fundação, identidade e conta

Criar projeto Spring Boot, módulos, PostgreSQL, Flyway, Docker Compose inicial, validação e erros padronizados. Implementar cadastro, senha com hash, login, logout, JWT curto e refresh token rotativo armazenado como hash, com detecção de reutilização e revogação da família. Abrir e consultar a própria conta. Introduzir papéis `CLIENTE`, `GERENTE` e `AUDITOR` e a checagem de propriedade no backend. Iniciar CI com compilação e testes de integração no PostgreSQL via Testcontainers.

**Concluída quando:** clientes não acessam contas alheias; tokens revogados ou reutilizados são rejeitados; uma instalação limpa sobe por Compose e passa na CI.

### Fase 2 — Ledger, depósito e extrato

Implementar contas contábeis, operações e lançamentos, incluindo conta de contrapartida do sistema para depósitos simulados. Criar depósito com `Idempotency-Key`, saldo derivado, extrato paginado com ordenação determinística, comprovante e estorno compensatório também idempotente. Definir escopo da chave por solicitante e tipo de operação, hash do payload normalizado, conflito para payload diferente e resposta persistida. O mecanismo será reutilizado na fase 3. Adicionar constraints, índices e controle de escrita; a credencial da aplicação não deve atualizar ou apagar lançamentos contabilizados.

**Concluída quando:** depósito e estorno permanecem balanceados; retries e chamadas simultâneas não duplicam crédito nem estorno; falha entre escritas causa rollback integral; o extrato permite reconstruir o saldo.

### Fase 3 — Chave Pix interna, transferência e concorrência

Cadastrar e resolver chaves internas. Transferir entre contas em uma transação com `Idempotency-Key` obrigatória. Vincular a chave ao solicitante e à operação, guardar hash do payload e resultado, impor unicidade no banco e devolver o resultado original em retries equivalentes; mesma chave com payload diferente gera conflito. Bloquear linhas estáveis das contas envolvidas com `SELECT ... FOR UPDATE` em ordem global antes de ler saldo e validar limites. Começar com `READ COMMITTED`, locks explícitos e retry limitado de falhas transacionais recuperáveis. Comparar `SERIALIZABLE` como exercício posterior, medindo conflitos.

Testar com PostgreSQL real:

| Cenário | Resultado esperado |
| --- | --- |
| Duas transferências concorrem por saldo suficiente para apenas uma | Só uma conclui |
| Duas requisições simultâneas usam a mesma chave | Uma movimentação |
| Mesma chave reaparece com payload diferente | Conflito sem nova movimentação |
| Commit ocorreu, resposta se perdeu e cliente tenta de novo | Retorna operação original |
| A → B e B → A ocorrem simultaneamente | Saldos corretos e conflitos tratados |
| Falha após parte das escritas | Rollback integral |

**Concluída quando:** esses testes concorrentes passam de forma repetível e depósito, transferência, saldo, extrato e comprovante funcionam em conjunto.

### Fase 4 — Limites, segurança avançada e entrega

Permitir solicitação de aumento de limite pelo cliente e aprovação ou rejeição pelo gerente. O auditor consulta dados de negócio em modo somente leitura, sem acesso a hashes de senha, tokens ou segredos TOTP. Adicionar TOTP com ativação confirmada e códigos de recuperação protegidos, defesa contra tentativas de login e, opcionalmente, login por OpenID Connect. Publicar imagem no GHCR, automatizar entrega, externalizar configuração e segredos, adicionar health checks e ensaiar backup e restauração.

**Concluída quando:** matriz de permissões está testada, instalação limpa funciona e backup restaurado é reconciliado.

### Fase 5 — Agendamentos e eventos

Criar agendamento, consulta e cancelamento anterior à execução. Especificar fuso de negócio e política para insuficiência de saldo. Executar cada ocorrência com identificador idempotente e disputa segura entre instâncias por claim, lease ou lock. Gravar outbox na mesma transação da movimentação; publicar em Kafka e consumir eventos com idempotência, retentativas e tratamento de falhas persistentes. Assumir entrega pelo menos uma vez.

**Concluída quando:** reinício de job, perda de resposta, parada após commit ou indisponibilidade do broker não perde eventos nem duplica efeitos financeiros.

### Fase 6 — Antifraude e análise manual

Aplicar regras preventivas antes da liquidação: valor atípico, volume de tentativas em uma janela, horário incomum e destinatário novo com valor alto. Usar Redis para contadores e rate limiting, com comportamento definido para indisponibilidade. Eventos pós-liquidação podem gerar alertas para investigação, mas não desfazem uma transferência. O `GERENTE` analisa casos com permissão específica.

Se houver estado "aguardando análise", reservar saldo de forma atômica: aprovação liquida uma única vez; rejeição ou expiração libera a reserva. Persistir decisões e motivos no PostgreSQL.

**Concluída quando:** aprovações concorrentes não liquidam duas vezes; saldo reservado não pode ser gasto; decisões têm ator e motivo.

### Fase 7 — Auditoria, observabilidade e recuperação

Consolidar trilha de ator, ação, recurso, instante, resultado e correlação, inclusive alterações de limites e decisões de fraude. Restringir alteração e exclusão da trilha pela aplicação; evitar segredos e dados pessoais desnecessários em logs. Adicionar Actuator, Prometheus e Grafana, reconciliação automática e alertas para divergência contábil, falhas e latência de transferência, espera por locks, deadlocks, replays de idempotência, atraso de agendamentos, reservas vencidas e idade da outbox.

**Concluída quando:** um roteiro reproduz interrupções, mensagens duplicadas e restauração, demonstrando consistência e recuperação. A trilha append-only protege contra alterações pela aplicação, mas não garante imutabilidade absoluta diante de administrador do banco; documentar esse limite.

## Estratégia de testes e validações

Cada fase tem um gate: implementar, testar e corrigir falhas concretas antes de avançar. Os testes de consistência devem usar PostgreSQL real via Testcontainers. Migrar banco vazio com Flyway em CI; isolar dados por teste. Em concorrência, controlar a largada das threads, usar timeout e repetir cenários críticos, sem depender de pausas artificiais.

| Fase | Evidência mínima automatizada |
| --- | --- |
| 0 | Revisão dos invariantes, estados, contratos HTTP e matriz de permissões com exemplos válidos e inválidos. |
| 1 | Cadastro, login, rotação e reutilização de refresh token, logout, autorização por proprietário, erros de validação e migration limpa. |
| 2 | Balanceamento no commit, valores inválidos, escala e arredondamento, depósito e estorno repetidos e simultâneos, rollback e reconstrução do saldo pelo extrato. |
| 3 | Concorrência por saldo, mesma chave e chaves distintas, chave com payload conflitante, resposta perdida após commit, A → B versus B → A, deadlock/retry e falha entre escritas. |
| 4 | Matriz de permissão por rota e recurso, auditor sem escrita, TOTP e recuperação, defesa contra login excessivo, build da imagem e backup restaurado com reconciliação. |
| 5 | Mesmo job disputado por dois workers, cancelamento versus execução, fuso e horário de verão, falta de saldo, reinício, broker indisponível e entrega duplicada da outbox. |
| 6 | Limiares das regras, Redis indisponível, duas aprovações concorrentes, expiração versus aprovação, reserva e liberação, trilha de decisão. |
| 7 | Reconciliação, alertas e métricas observáveis, falhas injetadas, restauração e negação de UPDATE/DELETE do ledger pela credencial da aplicação. |

**CI por alteração:** compilação, testes unitários e de integração, Flyway em banco vazio e checagens de formatação/análise estática configuradas. A aplicação não deve depender de geração automática do esquema pelo ORM. A publicação da imagem, a partir da fase 4, só ocorre após os gates.

**Jornada de validação:** executar via HTTP com dois clientes: abrir contas, criar depósito fictício, transferir, repetir a requisição, consultar saldos, extratos e comprovante. Guardar exemplos com dados fictícios e documentar comandos locais. A partir das fases 5–7, incluir agendamento, análise de suspeita e recuperação. Essa jornada complementa os testes automatizados.

**Reconciliação:** verificar débitos versus créditos por operação, saldo derivado versus eventual projeção por conta, reservas e vínculos entre transferências concluídas e lançamentos. Divergência falha o teste e gera alerta operacional; não se corrige silenciosamente.

## Extensões opcionais

- Rendimento diário: definir elegibilidade, arredondamento, contrapartida contábil e idempotência por conta/data.
- Cartão e fechamento de fatura: produto separado com compras, vencimento, pagamento e obrigações contábeis próprios.
- Frontend: começar por telas mínimas após a fase 3 e expandir conforme a API estabilizar.

## Ritmo de trabalho

Avançar fase a fase: implementar um fluxo completo, executar testes e CI, fazer revisão breve de falhas concretas e registrar o resultado. Priorizar testes de integração e concorrência para as garantias financeiras; mocks isolados não demonstram consistência. Antes de adicionar componentes, explicar qual falha ou requisito eles resolvem. O marco principal é o fim da fase 3.
