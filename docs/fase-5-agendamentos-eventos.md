# Fase 5 — Agendamentos e eventos

## Contrato

- Cliente: `POST /api/v1/schedules`, corpo com `destinationKey`, `amount`, `description` opcional e `dueAt` ISO-8601 **com offset** (ex.: `2027-01-15T10:00:00-03:00`). Retorna 201.
- `GET /api/v1/schedules`: até 100 ocorrências próprias, ordenadas por data e ID.
- `GET /api/v1/schedules/{id}`: consulta própria; outro proprietário recebe 404.
- `POST /api/v1/schedules/{id}/cancel`: cancelamento idempotente; 409 se a execução já terminou.
- Uma ocorrência por agendamento. A criação não reserva saldo e ainda não possui chave de idempotência: repetir POST cria outro agendamento. A execução financeira usa o UUID da ocorrência como chave no mecanismo existente.
- Estados: PENDING → COMPLETED, FAILED ou CANCELLED. Decisão terminal não é reaberta automaticamente.
- Fuso de negócio: America/Sao_Paulo, também usado nos limites da transferência. Persistência em timestamptz. Offset explícito evita ambiguidade em transições de horário de verão; não há recorrência em horário civil.
- Saldo insuficiente, limite excedido ou destinatário indisponível na execução: FAILED, sem movimentação nem outbox. O cliente deve criar outro agendamento se desejar.
- Falha técnica: rollback e nova tentativa do worker; o agendamento permanece PENDING.

## Consistência

O worker seleciona uma ocorrência vencida com FOR UPDATE SKIP LOCKED. Mantém o lock até o commit, incluindo transferência, conclusão da idempotência, outbox e estado final. Cancelamento usa o mesmo lock. Se o worker cair, a transação aborta e outro worker pode executar. Se cair após o commit, o estado terminal impede repetição.

A transferência agendada reutiliza o mesmo caminho contábil, ordenação de locks, saldo, limites e idempotência da transferência imediata. Um savepoint desfaz a reserva de idempotência nas falhas de negócio antes de registrar FAILED. Erros técnicos abortam a transação externa.

A migration V8 adiciona um trigger transacional para toda nova operação TRANSFER (imediata ou agendada). Eventos anteriores à migration não são retroalimentados. O contrato TransferCompleted v1 contém eventId, operationId, contas, valor e instante; não contém segredos ou dados de login.

## Entrega

Kafka: tópico `fintech.transfers.v1`, chave eventId, confirmação acks=all. Publicadores disputam linhas da outbox com SKIP LOCKED. Falha preserva o evento e registra tentativas/erro; retry após 10 segundos, sem descarte por quantidade máxima. Broker lento ocupa apenas o worker de publicação (pool de três threads). Cada chamada processa uma ocorrência/evento para limitar a duração dos locks.

A confirmação de publicação é gravada após o ACK: uma queda nessa janela permite duplicatas. O consumidor grava a caixa de entrada consumed_events com unicidade por eventId, em uma transação, antes do commit do offset. Seu efeito é registrar o recebimento; não movimenta dinheiro. Falha técnica restaura a posição do consumidor e provoca retry. JSON inválido ou versão/tipo inválidos vão para event_failures, com tópico/partição/offset e payload, antes de confirmar o offset; isso evita bloqueio permanente da partição.

Falhas persistentes exigem operação: consultar event_failures, corrigir a origem e republicar um evento válido. Falhas técnicas da outbox continuam sendo tentadas; consultar attempts, last_error e published_at para diagnóstico. Não há painel, alerta ou API administrativa de replay nesta fase.

## Operação e validação

Compose inclui PostgreSQL e Kafka KRaft de nó único com volume persistente, adequado ao ambiente didático local. Não configura alta disponibilidade. Definir APP_KAFKA_BOOTSTRAP em instalações externas. APP_JOBS_ENABLED=false desliga jobs (usado pelos testes).

Executar `mvn verify` com Java 25 e Docker ativo. TransferIntegrationTest inclui PostgreSQL e Kafka reais via Testcontainers e cobre disputa entre workers, cancelamento concorrente, repetição do job, rollback técnico, saldo insuficiente, contrato HTTP, broker indisponível, republicação após ACK e quarentena de mensagens inválidas. A suíte existente também passa a verificar transferências com o trigger de outbox instalado.

Validação local em 12/11/2026:
- `mvn -q -DskipTests package`: compilação e empacotamento passaram.
- Após o usuário iniciar Docker, `mvn test -q`: 39 testes passaram.
- Gate final `mvn -q verify`, incluindo falha injetada no banco do consumidor e redelivery sem reinício: **40 testes, zero falhas, zero erros e zero ignorados** (31 de transferências/agendamentos/eventos, 6 de identidade/ledger, 2 MFA e 1 fundação).
- PostgreSQL 17 e Kafka 4.1.1 reais via Testcontainers; Flyway de V1 a V8 aplicado em bancos vazios. Cenários concorrentes de workers e cancelamento repetidos três vezes.
- `docker compose config --quiet` e `git diff --check`: passaram.
- Jornada HTTP de identidade, transferências, autorização e agendamentos coberta pela suíte. Execução agendada e entrega ao broker verificadas por chamadas aos mesmos serviços usados pelos jobs, com jobs automáticos desabilitados para controlar a concorrência.
- Corrigidos durante implementação: restauração da posição do consumidor após falha de banco, quarentena de JSON inválido e inicialização tardia dos clientes Kafka quando jobs estão desativados.

Fase 5 concluída no gate local. Não foram executados novo deploy, publicação de imagem, CI remota ou smoke da aplicação completa pelo Compose. O Compose foi validado sintaticamente; os serviços PostgreSQL e Kafka foram exercitados por Testcontainers. Não há alteração nem início da fase 6.

Limitações deliberadas: criação de agendamentos sem deduplicação HTTP, ocorrência única, listagem limitada a 100, Kafka local sem alta disponibilidade e tratamento operacional de quarentena sem painel/replay automático. Nenhuma dessas limitações altera a idempotência da execução financeira ou o contrato de entrega pelo menos uma vez.
