# Fase 6 — antifraude e análise manual

Entrega local validada em 12/11/2026. Dinheiro e regras são didáticos; não existe integração com o Pix real. A fase 7 permanece pendente.

## Política preventiva

A mesma avaliação atende transferências imediatas e ocorrências agendadas. Antes de movimentar dinheiro, bloqueiam-se as contas na ordem global já usada pelo projeto, verificam-se saldo disponível e limites, e avaliam-se as regras abaixo. Qualquer regra gera um caso `PENDING`, sem lançamentos ou evento de liquidação.

| Regra | Limiar inclusivo para análise |
| --- | --- |
| `ATYPICAL_AMOUNT` | Valor de pelo menos R$ 5.000; ou pelo menos R$ 500 e três vezes a média das transferências liquidadas nos últimos 30 dias, havendo ao menos três operações nesse histórico. |
| `ATTEMPT_VOLUME` | A partir da sexta tentativa na janela Redis de 60 segundos por cliente. |
| `UNUSUAL_HOUR` | Das 00:00 até antes de 06:00, America/Sao_Paulo, com valor de pelo menos R$ 500. |
| `NEW_RECIPIENT_HIGH_AMOUNT` | Pelo menos R$ 2.000 para uma conta destinatária sem transferência anterior liquidada desse cliente. |

Valores inferiores aos limiares seguem o fluxo anterior. Os limites financeiros continuam prevalecendo: o limite inicial por operação é R$ 1.000; aumentos aprovados são necessários para exercitar regras com valores maiores. Conhecimento do destinatário usa a identidade da conta, não apenas a chave Pix.

O contador Redis usa Lua para executar `INCR` e a expiração inicial atomicamente, conforme o [padrão documentado pelo Redis](https://redis.io/docs/latest/commands/incr/). A janela começa na primeira tentativa, não desliza a cada chamada. Tentativas que chegam à validação de saldo/limites são contadas mesmo se essas validações ou a transação falharem. Payload malformado, origem/destino inválidos e ausência de autenticação não entram nesse contador. A partir da 21ª tentativa, devolve HTTP 429 sem criar nova reserva. Replays já persistidos não consomem tentativas; retries de uma transação que sofreu rollback podem consumir outra tentativa.

Falha ou timeout do Redis devolve HTTP 503 para novas transferências, sem movimentação, caso ou outbox. Não há fallback em memória entre instâncias. A liquidação de um caso já analisado não precisa repetir o contador nem as regras: revalida conta, chave, saldo e limites no PostgreSQL. Consultas e replays persistidos continuam disponíveis. Redis reiniciado pode perder os contadores temporários; nunca perde dinheiro nem decisões, que ficam no PostgreSQL. O timeout de conexão/comando é de um segundo.

## Reserva, idempotência e estados

A migration V9 acrescenta `fraud_cases`, `fraud_reviewers` e o vínculo do agendamento ao caso. O próprio caso pendente representa a reserva; não há uma segunda projeção monetária para sincronizar. Saldo disponível = saldo contábil menos soma dos casos pendentes. Transferências e estornos de depósitos usam esse disponível sob lock da conta. O endpoint de saldo devolve `amount`, `reserved` e `available` em um único snapshot SQL.

Criação do caso e reserva acontecem no mesmo commit. O caso vincula cliente, chave de idempotência, hash normalizado do payload, origem, destino, valor, regras, criação e prazo de 30 minutos. A unicidade por cliente/chave, os locks e a nova consulta após adquirir o lock impedem reservas duplicadas. Payload diferente recebe 409. Enquanto pendente, um replay retorna o mesmo caso; após aprovação, retorna a operação liquidada; após rejeição/expiração, retorna o resultado terminal. Para tentar uma nova operação depois de um resultado terminal, é necessária outra chave.

| Transição | Efeito atômico |
| --- | --- |
| `PENDING` → `APPROVED` | Revalida condições financeiras, desconsidera somente a própria reserva ao calcular disponível/limite, liquida pela lógica existente, completa idempotência financeira e outbox, registra gerente/instante/motivo, libera reserva. |
| `PENDING` → `REJECTED` | Registra gerente/instante/motivo e libera reserva, sem lançamentos. |
| `PENDING` → `EXPIRED` | Registra instante e motivo `Prazo de análise expirado`; ator automático identificado pelo estado `EXPIRED`, com `decided_by` nulo; libera reserva. |

Decisões disputam os locks das contas e depois o caso. A primeira decisão terminal prevalece; reenvios e decisões posteriores devolvem esse resultado sem alterá-lo. O vencimento é verificado com o relógio do PostgreSQL depois dos locks; uma aprovação iniciada antes do prazo, mas que adquire o lock após o prazo, expira. A rotina de expiração roda uma vez por segundo e processa um caso por chamada. Reservas vencidas continuam bloqueando saldo até essa transição persistir, inclusive durante indisponibilidade do worker; nunca são liberadas silenciosamente por uma consulta.

Falha técnica na aprovação reverte lançamentos, outbox, idempotência financeira e decisão juntos, mantendo a reserva pendente. Se conta/chave/limites mudarem e impedirem a liquidação, o caso também permanece pendente para rejeição ou expiração. Reservas pendentes consomem o limite diário de forma conservadora, mesmo se atravessarem a virada de dia; a aprovação usa os limites vigentes.

O agendamento passa a `REVIEW`, expõe `fraudCaseId` e não é executado novamente pelo worker. A decisão atualiza o agendamento para `COMPLETED` com a operação ou `FAILED` com `REJECTED`/`EXPIRED`, na mesma transação. Cancelamento continua permitido somente antes da execução (`PENDING`/`CANCELLED`); em `REVIEW`, a liberação ocorre por decisão ou expiração.

Eventos `TransferCompleted` só são criados na liquidação. O consumidor e a deduplicação da fase 5 permanecem em uso. Nenhum evento pós-liquidação desfaz uma transferência automaticamente.

## API e permissão específica

- `POST /api/v1/transfers`: preserva HTTP 201; `status=AWAITING_REVIEW` identifica um caso criado, e `id` é seu UUID. `COMPLETED` continua identificando uma operação contabilizada.
- `GET /api/v1/transfers/{id}`: aceita UUID de caso ou operação; cliente consulta o próprio caso. O recibo simples preserva as permissões anteriores de gerente/auditor e não expõe regras ou a lista de investigação.
- `GET /api/v1/admin/fraud-cases`: lista até 100 casos, mais recentes primeiro, com regras, estado, prazo, operação e trilha da decisão. Exige GERENTE ativo cadastrado em `fraud_reviewers`.
- `POST /api/v1/admin/fraud-cases/{id}/decision`: mesma permissão específica; corpo `{"approve":true,"reason":"Origem confirmada"}`. Motivo obrigatório de 1 a 500 caracteres. Sem permissão, 403; caso inexistente, 404.

A permissão específica é consultada no banco em cada análise, não inferida apenas de um JWT de gerente. Provisionamento administrativo, depois de criar/promover o usuário conforme o guia da fase 4:

```sql
insert into fraud_reviewers(user_id)
select id from app_users
where login = 'gerente@example.test' and role = 'GERENTE' and status = 'ACTIVE'
on conflict do nothing;
```

Não há endpoint público de concessão dessa permissão.

## Validação executada

- `mvn -q verify`: **65 testes, zero falhas, erros ou ignorados**. Inclui PostgreSQL 17, Kafka 4.1.1 e Redis 7.4 reais via Testcontainers e migrations V1–V9 em banco vazio.
- Limiares de valor absoluto/relativo, mínimo de histórico, destinatário novo, volume e limites de horário no fuso de negócio.
- Três repetições de cada disputa crítica: duas aprovações; aprovação/rejeição; expiração/aprovação; reserva/gasto; mesma chave suspeita criando uma única reserva.
- Saldo reservado indisponível para outra transferência e para estorno; liberação por rejeição/expiração; ator e motivo persistidos; permissão específica, usuário bloqueado, papéis indevidos e propriedade do caso.
- Redis realmente pausado: nova transferência devolve 503, replay liquidado funciona e retry após recuperação liquida uma vez. Contagem de tentativas fracassadas, TTL e bloqueio HTTP 429.
- Falha injetada na outbox durante aprovação: rollback integral, caso ainda pendente e retry concluído. Agendamento passa por análise e termina com a aprovação; replay de caso já rejeitado termina em falha sem tentar contabilizar o UUID do caso.
- Regressões das fases anteriores, incluindo concorrência financeira, cancelamento de agendamento, broker indisponível, duplicatas e retry do consumidor.
- Build Docker e instalação Compose isolada (`fintech-phase6`), health `UP`, jornada HTTP com cadastro/login, contas, depósito, transferências, criação de caso, reserva, retry, aprovação repetida, saldos, extrato e comprovante. **Seis eventos confirmados no consumidor Kafka**.
- `git diff --check` sem erros.

O teste de indisponibilidade revelou timeout ausente no perfil de testes (a configuração de testes substitui o YAML principal). Esse perfil foi corrigido e o gate integral repetido com sucesso.

## Reproduzir a jornada local

A partir da fase 7, configure também `APP_DB_PASSWORD` e siga o [procedimento para volumes existentes](fase-7-auditoria-observabilidade-recuperacao.md#instalação-e-atualização) antes de reutilizar este roteiro.

Exporte duas chaves aleatórias de pelo menos 32 bytes em Base64 em `APP_JWT_SECRET_BASE64` e `APP_MFA_SECRET_BASE64`. Use portas livres e um projeto isolado:

```sh
docker compose -p fintech-phase6 up -d --build
python3 scripts/verify-fraud.py
docker compose -p fintech-phase6 stop
```

O script usa apenas a biblioteca padrão do Python, cria dados fictícios e provisiona um gerente de teste diretamente no PostgreSQL desse projeto. Nunca execute contra ambiente compartilhado ou produção. `SMOKE_COMPOSE_PROJECT` e `SMOKE_API_URL` permitem selecionar outro projeto exclusivo/porta. A parada preserva os volumes e dados de teste. Para execução fora do Docker, configure `REDIS_HOST`/`REDIS_PORT` além das variáveis de banco/Kafka já existentes.

## Limites e pendências

CI remota, publicação de imagem e implantação externa não foram executadas. As regras e os limiares são fixos e didáticos; não há treinamento, painel web ou API de configuração. A listagem tem limite de 100 e não possui paginação. O job processa uma expiração por segundo; filas grandes podem manter reservas vencidas bloqueadas por mais tempo. Redis local é de nó único e sem persistência; a perda do contador reinicia a janela. Alertas pós-liquidação, métricas de filas/reservas e consolidação/proteção da trilha de auditoria ficam na fase 7.
