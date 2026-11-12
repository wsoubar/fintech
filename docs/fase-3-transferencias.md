# Fase 3 — chaves internas e transferências

## Contratos

| Operação | Endpoint | Permissão |
| --- | --- | --- |
| Criar/obter a chave aleatória da conta ativa | POST /api/v1/pix-keys | CLIENTE |
| Listar chaves próprias | GET /api/v1/pix-keys/me | CLIENTE |
| Resolver chave interna ativa | GET /api/v1/pix-keys/{key} | CLIENTE |
| Transferir da própria conta | POST /api/v1/transfers | CLIENTE |
| Consultar comprovante | GET /api/v1/transfers/{id} | Origem, destino, GERENTE ou AUDITOR |

Uma conta tem uma chave aleatória ativa neste marco. Repetir a criação retorna a mesma chave. O UUID é normalizado e não pode ser reassociado ou reutilizado após remoção; a API de remoção fica para uma evolução. A resolução expõe somente chave, identificador da conta e data de criação, sem login ou credenciais.

Transferência exige cabeçalho `Idempotency-Key` UUID e corpo:

```json
{
  "destinationKey": "550e8400-e29b-41d4-a716-446655440000",
  "amount": "25.00",
  "description": "Teste"
}
```

A origem é sempre obtida do usuário autenticado. O comprovante contém ID, estado COMPLETED, contas de origem e destino, chave de destino, valor decimal em string, descrição e instante. Replays retornam o mesmo comprovante com HTTP 201. Terceiros recebem 404 ao consultar comprovantes. Origem e destino também podem consultá-los em /operations/{id} e veem seus próprios lançamentos no extrato.

## Consistência e limites

A migration V6 amplia o ledger com o tipo TRANSFER e valida no commit: exatamente um débito na origem, um crédito no destino, mesma quantia, titularidade da origem e correspondência da chave ao destino. Os dados das operações e lançamentos permanecem imutáveis.

Protocolo obrigatório:
1. Adquirir a chave idempotente na transação.
2. Identificar origem pelo usuário e destino pela chave.
3. Bloquear ambas as linhas de conta com ORDER BY id FOR UPDATE, usando a ordenação UUID do PostgreSQL.
4. Revalidar estados e chave, consultar saldo e limites com READ COMMITTED.
5. Persistir operação, débito, crédito e resultado idempotente; responder somente após commit.

Depósitos e estornos continuam bloqueando a mesma linha estável de conta. O extrato e o saldo são derivados dos lançamentos. Não há cache de saldo.

Limites iniciais de demonstração: 1.000 BRL por operação e 5.000 BRL por dia, persistidos em cada conta. O dia é definido em America/Sao_Paulo, com intervalo semiaberto. O instante vem do PostgreSQL após a aquisição dos locks, para que uma espera atravessando meia-noite não consuma o dia anterior. O total diário é a soma de transferências contabilizadas de saída; replays não consomem novamente. A interface de aprovação de alterações pertence à fase 4.

## Idempotência e recuperação

Depósito, estorno e transferência usam o mesmo componente transacional. Escopo: ator, tipo de operação e UUID da requisição. Para transferência, o hash usa chave de destino normalizada, valor com escala 2 e descrição sem espaços nas extremidades, com campos codificados sem ambiguidade.

- Commit concluído: retry recupera o comprovante original, mesmo após alteração posterior de saldo ou status da conta.
- Mesma chave com outro payload: 409, sem nova movimentação.
- Erro de negócio ou falha antes do commit: rollback também da chave. Uma nova tentativa com a mesma chave pode ser processada se as condições mudarem.
- Registros concluídos não expiram nesta versão; não apagar uma chave para permitir repetição.
- SQLStates 40001, 40P01 e 55P03: até três tentativas, cada uma em nova transação, com a mesma chave e pequena espera entre tentativas.
- Esgotamento das tentativas: 503, orientando reenvio com a mesma chave.
- Erros de negócio (4xx) e outras falhas de banco não recebem retry automático.

Cada tentativa tem timeout transacional de 20 segundos e lock_timeout de 3 segundos. A publicação de eventos e operações externas não participa desta fase.

## Verificações automatizadas

A suíte TransferIntegrationTest usa HTTP real e PostgreSQL via Testcontainers. Inclui:
- Criação e resolução de chave, autorização por papel e por participante, comprovante e reconstrução de saldo pelo extrato.
- Reenvio após commit, simulando resposta perdida; normalização e conflito de payload.
- Disputa por saldo insuficiente, mesma chave simultânea e A → B versus B → A, repetidos três vezes.
- Disputa por limite diário e validação por operação.
- Valores inválidos, auto-transferência, chave inexistente e contas bloqueadas.
- Transferência concorrente com estorno de depósito.
- Falha PostgreSQL injetada após o débito: rollback de operação, lançamentos e chave; retry posterior bem-sucedido.
- SQLStates recuperáveis injetados pelo banco: nova transação, um único efeito e limite de três tentativas. Esses testes verificam o tratamento dos códigos; não simulam um deadlock real do PostgreSQL.
- Reconciliação após cada caso: duas partidas por operação, totais iguais ao valor e ausência de saldo negativo de clientes.

Validação em 12/11/2026: [CI 43249706535](https://github.com/wsoubar/fintech/actions/runs/43249706535) aprovada na primeira execução. Foram 25 testes, sem falhas, erros ou testes ignorados: 20 casos de transferências, quatro de identidade/ledger e um de inicialização. Build da imagem e smoke test da API com PostgreSQL pelo Compose também aprovados.
