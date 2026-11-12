# Fase 7 — auditoria, observabilidade e recuperação

## Auditoria e permissões

A migration V10 cria `audit_events`, uma trilha com ator UUID (nulo para sistema/solicitação anônima), ação, tabela ou rota, recurso UUID, instante do banco, resultado, correlação UUID e origem. Triggers registram operações contabilizadas, contas e mudanças de limites, solicitações/decisões de limite, casos/decisões de fraude, agendamentos, chaves internas e alterações de papel/status de identidade. Essas escritas compartilham a transação do negócio: falhar a auditoria financeira reverte a movimentação, a idempotência e a outbox.

`X-Correlation-ID` aceita UUID e é devolvido na resposta; ausente/inválido, o servidor gera outro. O filtro cobre requisições `/api/`, incluindo falhas de autenticação/autorização. A correlação entra nas transações por `set_config(..., true)`, sem vazar entre conexões reutilizadas. Requisições HTTP terminam com um registro independente, inclusive quando o negócio fez rollback. Falha nessa escrita HTTP incrementa `fintech_audit_write_failures_total`; a auditoria financeira já commitada continua protegida. Uma interrupção abrupta entre commit e conclusão HTTP pode deixar apenas o registro de negócio.

A trilha não copia corpos, query strings, URLs arbitrárias, justificativas, logins, senhas, tokens, segredos TOTP ou payloads de eventos. Guarda apenas a rota resolvida pelo framework, ou `UNMATCHED` quando ela não existe. Motivos das decisões permanecem nas tabelas de negócio, vinculados pelo UUID do recurso. A ação `ACCOUNT_LIMITS` distingue alteração de limites da abertura/alteração de estado da conta. Não há IDs de clientes nas labels de métricas.

Somente `AUDITOR` consulta `GET /api/v1/admin/audit-events?correlation=<UUID>&limit=100`, limitado a 100 registros mais recentes. Cliente e gerente recebem 403; a rota não oferece escrita. Para investigação histórica extensa, usar consulta administrativa com filtros por instante/correlação; não há paginação por cursor nesta entrega.

V10 também importa operações e decisões de limite/fraude anteriores com origem `BACKFILL`, preservando ator, resultado e instante originais. A correlação histórica é nova: não existe informação suficiente para reconstruir a requisição antiga. O backfill representa operações e decisões finais existentes, sem inventar estados intermediários já perdidos.

`fintech_runtime` é um grupo PostgreSQL sem login e sem propriedade dos objetos. O login `fintech_app` herda esse grupo. Ele pode selecionar/inserir operações, lançamentos e auditoria, mas não atualizar, excluir, truncar ou desativar suas triggers. O ledger mantém as constraints diferidas e proteções anteriores; auditoria também rejeita UPDATE/DELETE e TRUNCATE por trigger. A aplicação não provisiona analistas de fraude: `fraud_reviewers` é somente leitura para o runtime.

**Limite da garantia:** isso protege a trilha contra alteração pela credencial de execução. Um administrador, superusuário ou proprietário do banco pode modificar permissões, desativar triggers ou adulterar dados. Não há garantia de imutabilidade absoluta nem armazenamento externo inviolável. No Compose didático, as credenciais de migração também chegam ao processo para o Flyway; em implantação com separação de confiança, executar migrations com um job administrativo e retirar essas credenciais do processo da API.

## Instalação e atualização

Além de `APP_JWT_SECRET_BASE64` e `APP_MFA_SECRET_BASE64`, configure `APP_DB_PASSWORD` com uma senha local não versionada. O Compose usa `fintech` apenas para bootstrap/migration e `fintech_app` no pool de execução. `DB_PASSWORD` continua sendo a senha administrativa. O script `ops/postgres/init-app.sh` cria o login com a senha recebida pelo ambiente no primeiro boot de um volume vazio; V10 atribui os privilégios.

Para volume **existente**, o init do PostgreSQL não executa novamente. Provisione o login antes de trocar a aplicação para a nova configuração; não apague o volume. Com as variáveis exportadas:

```sh
docker compose exec -T -e APP_DB_PASSWORD db psql -X -U fintech -d fintech -v ON_ERROR_STOP=1 <<'SQL'
\getenv runtime_password APP_DB_PASSWORD
SELECT format('CREATE ROLE fintech_app LOGIN PASSWORD %L', :'runtime_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname='fintech_app') \gexec
SQL
```

V10 cria o grupo e concede a associação ao login. Se o login já existir, mantenha a senha correspondente em `APP_DB_PASSWORD`; sua rotação é uma operação administrativa separada. As migrations exigem privilégio para criar/conceder o grupo e propriedade dos objetos; serviços PostgreSQL gerenciados podem exigir provisionamento prévio pelo administrador.

```sh
docker compose --profile observability up -d --build
curl --fail http://localhost:8080/readyz
```

Com porta de gestão separada, os probes na API passam a ser `/readyz` e `/livez`. Os endpoints `/actuator/health`, `/actuator/info` e `/actuator/prometheus` ficam na porta interna 8081. A porta de gestão não é publicada pelo Compose; `/actuator/prometheus` na porta da API é negado. Não configure gestão e API na mesma porta: a autorização das métricas exige portas distintas. Fora de contêineres, restrinja a porta 8081 na rede da máquina. Prometheus fica em `http://localhost:9090` e Grafana em `http://localhost:3000`, ambos publicados apenas em loopback. Grafana usa `admin` e `GRAFANA_ADMIN_PASSWORD` (padrão explícito apenas para desenvolvimento local).

Para executar Java fora do Compose com a mesma separação, use `DB_USER=fintech_app`, `DB_PASSWORD` igual à senha runtime e `DB_MIGRATION_USER=fintech`/`DB_MIGRATION_PASSWORD` iguais às credenciais administrativas. `APP_DB_URL` permite apontar o Compose para outro banco, empregado somente no ensaio de restauração; `DB_URL` configura diretamente a aplicação fora do Compose.

## Reconciliação e métricas

`OperationalMonitor` executa por padrão a cada 15 segundos (`app.monitor.interval-ms`). Cada execução usa `REPEATABLE READ`, timeout de 15 segundos e um snapshot consistente; persiste contagem/instante em `reconciliation_runs`. Exporta o último resultado completo por Micrometer. Scrapes não executam consultas no banco. Se a execução falhar, mantém o último snapshot, incrementa `fintech_reconciliation_failures_total` e deixa o timestamp envelhecer. O timestamp inicial é zero para sinalizar ausência de uma primeira reconciliação bem-sucedida.

A view `reconciliation_issues` verifica:

- Quantidade, soma de débitos/créditos e contrapartidas de cada operação.
- Saldo disponível negativo, considerando reservas pendentes.
- Vínculos de casos aprovados com ator, origem, destino, chave e valor da transferência.
- Vínculos de agendamentos concluídos ou aguardando análise.
- Transferências sem outbox, inbox incompatível com a outbox e resultados de idempotência incompletos/incompatíveis.
- Operações sem trilha de contabilização.

Não existe projeção de saldo: o saldo continua derivado dos lançamentos. Reservas vencidas geram um sinal operacional próprio, sem serem liberadas ou corrigidas pela reconciliação. Divergências não são corrigidas silenciosamente.

As séries `fintech_*` cobrem divergências, último sucesso, duração/resultado de transferências (incluindo execuções agendadas e decisões manuais), tempo para obter locks de contas, retries, replays por tipo, esperas atuais por lock, maior espera, deadlocks do banco, atraso de agendamentos, quantidade de reservas vencidas, idade da outbox e eventos em quarentena. A espera por lock amostrada inclui apenas sessões da credencial conectada; o timer de aquisição de contas complementa a amostragem. O timer de aquisição registra aquisições bem-sucedidas; timeouts entram em falhas/retries. Deadlocks são cumulativos desde o reset das estatísticas do PostgreSQL.

`ops/prometheus/alerts.yml` tem 13 alertas: divergência; reconciliação desatualizada; alvo indisponível; falhas e p95 de transferências; espera por lock; deadlocks; excesso de replays; atraso de agendamentos; reservas vencidas; idade da outbox; quarentena de eventos; falha de auditoria HTTP. Os limiares e períodos estão no arquivo, e são parâmetros iniciais didáticos. Grafana provisiona datasource e dashboard de 12 painéis. A documentação oficial descreve [exposição por Micrometer](https://docs.spring.io/spring-boot/reference/actuator/metrics.html) e [testes de regras com promtool](https://prometheus.io/docs/prometheus/latest/configuration/unit_testing_rules/).

Alertas ficam observáveis em `/alerts` no Prometheus. Entrega externa por e-mail/Slack/PagerDuty requer configuração de Alertmanager e destinatários, fora do escopo local. O histórico em PostgreSQL/Prometheus/Grafana é persistido em volumes. Retenção/arquivamento da auditoria e de `reconciliation_runs` exige política administrativa; não há exclusão automática. A reconciliação integral deve ser reavaliada com o volume de dados antes de uso em escala.

## Validação e recuperação

Gate local: `mvn -q verify`, **74 testes, zero falhas, erros ou ignorados** com PostgreSQL 17, Kafka 4.1.1 e Redis 7.4 reais via Testcontainers. Inclui regressão das fases anteriores, migração de banco da fase 6 com dados/histórico, correlação e permissões da auditoria, rollback da trilha junto com o negócio, corrupção administrativa detectada, dois deadlocks reais e métricas de espera/deadlock. O ensaio encontrou e corrigiu uma falha de reinício sem broker: a resolução DNS na construção dos clientes Kafka impedia a API de iniciar. Os clientes agora são criados nas tentativas de publicação/consumo; a API inicia, a outbox persiste o erro e os jobs tentam novamente. Há regressão para endereço de broker não resolvível. Uma falha injetada na escrita da auditoria impede a transferência inteira; removida a falha, a mesma chave pode concluir.

A instalação limpa foi construída pelo Dockerfile e migrada até V10, com pool `fintech_app`. A jornada `scripts/verify-fraud.py` passou: cadastro/login, contas, depósito, cinco transferências, reserva e análise, aprovação/replay, saldos/extrato/comprovante e seis eventos consumidos no Kafka.

```sh
# Apenas em um projeto Compose exclusivo de teste já iniciado.
export SMOKE_COMPOSE_PROJECT=fintech-phase7-final
export FINTECH_RECOVERY_TEST=1
export FINTECH_IMAGE=fintech-phase7:local
python3 scripts/verify-fraud.py
VERIFY_MONITORING=1 python3 scripts/verify-recovery.py

docker compose -p "$SMOKE_COMPOSE_PROJECT" exec -T prometheus \
  promtool check rules /etc/prometheus/alerts.yml
docker compose -p "$SMOKE_COMPOSE_PROJECT" exec -T prometheus \
  promtool test rules /etc/prometheus/alerts.test.yml
```

As duas chaves e `APP_DB_PASSWORD` devem continuar exportadas para interpolação do Compose. `FINTECH_IMAGE` deve identificar a imagem já construída para esse projeto. O script de recuperação aceita somente API local e exige identificação explícita do ambiente de teste. Ele interrompe processos e altera fixtures; não deve ser usado em um banco compartilhado.

O roteiro para Kafka, falhas e restauração:

1. Cria dois clientes e um gerente fictícios e deposita 100 BRL.
2. Para o broker, transfere 4 BRL e comprova a outbox pendente.
3. Mata a aplicação com SIGKILL após o commit, reinicia e repete a chave; comprova a mesma operação e saldos 96/4.
4. Com `VERIFY_MONITORING=1`, envelhece explicitamente a fixture da outbox em dois minutos e pausa sua retentativa; espera o alerta `FintechOutboxOld` entrar em `firing` e verifica os 12 painéis provisionados do Grafana.
5. Reinicia o Kafka e libera a retentativa, aguardando inbox e confirmação de consumo. Republica o mesmo evento simulando perda do marcador de publicação; espera o lag do grupo zerar e comprova uma única inbox e os mesmos saldos.
6. Para a aplicação, gera `pg_dump -Fc` em arquivo temporário com permissão 0600 e restaura em outro banco com nome exclusivo.
7. Compara hashes do conteúdo das 18 tabelas de negócio/operação, reconcilia origem e restauração, verifica permissões runtime e os vínculos da idempotência/outbox/inbox.
8. Executa a API contra o banco restaurado e repete a requisição por HTTP: mesma operação e saldos. Por fim, repõe a configuração original da API.

O ensaio local final passou no projeto `fintech-phase7-final`; preservou o dump `/tmp/fintech-phase7-ijl0rpc1.dump` (0600) e o banco `fintech_restore_12b8701d7961`. Após verificar os resultados, os serviços de teste foram parados, preservando containers e volumes. O script preserva o dump e o banco restaurado e informa seus caminhos/nomes. Roles são objetos do cluster: em restauração em outro servidor, provisionar os logins/grupos antes de restaurar os grants. As chaves externas JWT/TOTP também devem ser recuperadas por um processo separado de gestão de segredos; não estão no dump. O ensaio restaura PostgreSQL e preserva o volume Kafka do teste; recuperação integral de um cluster Kafka e alta disponibilidade não são demonstradas pelo Compose de um único broker.

A CI foi atualizada para executar jornada de antifraude, recuperação e testes das regras antes de publicar a imagem. CI remota, publicação GHCR e implantação externa **não foram executadas nesta entrega**. Não houve commit ou push. As extensões opcionais do plano não foram iniciadas.
