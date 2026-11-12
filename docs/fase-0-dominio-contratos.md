# Fase 0 — domínio e contratos iniciais

## Escopo

Sistema didático com valores fictícios em BRL e chaves Pix **internas**. Nenhum endpoint conversa com o Pix real. Um cliente tem uma conta de depósito ativa por vez. Não há cheque especial, crédito, rendimento nem cartão no núcleo.

Depósito simulado é uma operação administrativa do GERENTE, com justificativa e limite configurável por operação. Não representa entrada real de dinheiro. CLIENTE pode transferir apenas da própria conta. AUDITOR consulta dados de negócio, sem poder movimentar valores ou acessar credenciais.

## Valores, saldos e contabilidade

- Toda entrada monetária é decimal positiva, com no máximo duas casas; valores com fração menor que centavo são rejeitados, nunca arredondados implicitamente. Persistir em NUMERIC(19,2), limitar magnitude antes de gravar, usar BigDecimal no Java e normalizar escala para 2.
- Usar contas contábeis do tipo PASSIVO_CLIENTE e ATIVO_CONTRAPARTIDA_SIMULADA. Em conta do cliente, **crédito aumenta** saldo e **débito diminui** saldo. Saldo contábil = créditos - débitos. Depósito: débito na contrapartida do sistema e crédito no cliente. Transferência: débito no cliente origem e crédito no destino. Estorno cria a operação inversa vinculada à original.
- Cada operação contabilizada possui pelo menos dois lançamentos e total debitado igual ao creditado. O mesmo identificador de operação associa todos os lançamentos. Um caminho controlado no banco deve impedir commit desbalanceado; a constraint trigger diferida e as permissões de escrita serão definidas na migration.
- Saldo disponível = saldo contábil - reservas ativas. Nunca negativo para conta de cliente. Na fase 3, bloquear a linha estável da conta antes de calcular o saldo. Qualquer fluxo futuro que gaste, reserve ou libere disponibilidade deve seguir o mesmo protocolo.
- Lançamentos contabilizados são imutáveis para a credencial da aplicação. Cancelar operação contabilizada significa estornar uma vez; não apagar linhas. Reconciliar lançamentos e operações após cada teste financeiro e em job futuro.

## Identidade, autorização e segurança

| Papel | Acesso inicial |
| --- | --- |
| CLIENTE | Criar e ler a própria conta, registrar a própria chave, consultar o próprio saldo/extrato, transferir da própria conta para chave interna |
| GERENTE | Consultar operações necessárias à gestão, criar depósito simulado com justificativa, aprovar limites e analisar alertas conforme fases futuras |
| AUDITOR | Consultar contas, operações e trilha de auditoria em modo leitura; nenhum dado de senha, token ou segredo TOTP |

Autorização por papel **e por recurso** ocorre no backend; identificador informado pelo cliente não altera a titularidade. JWT de curta duração identifica sujeito, papéis e prazo; refresh token rotativo tem hash persistido, família e estado. Reutilização de token consumido revoga a família. Logout revoga refresh tokens; access token já emitido permanece válido até expirar, salvo mecanismo adicional de revogação. Definir TTLs e política de sessão na fase 1.

## Chave interna e contas

- Conta tem identificador UUID, titular, status ATIVA/BLOQUEADA/ENCERRADA, timestamps e vínculo com a conta contábil. Uma conta encerrada não recebe nem envia; encerramento exige saldo e reservas zerados.
- Para o primeiro marco, chave Pix é um identificador aleatório gerado pelo servidor (UUID canônico), único, não reutilizado após remoção. Evita armazenar CPF, telefone ou e-mail neste exercício. Normalizar e validar na entrada; resolução não revela dados pessoais além do nome de exibição estritamente necessário.
- Não transferir para a mesma conta, conta inexistente ou indisponível. Definir política de tratamento sem revelar dados indevidos a clientes não autorizados.

## Estados de operação

| Tipo | Estados e transições |
| --- | --- |
| Depósito simulado | Recebido → Contabilizado; falha antes do commit não cria operação contabilizada |
| Transferência imediata | Recebida → Contabilizada; rejeição de regra/saldo → Rejeitada, sem lançamentos |
| Estorno | Nova operação Contabilizada, ligada à original; restrição única impede segundo estorno integral |
| Agendamento (fase 5) | Pendente → Executando → Concluído ou Falhou; Pendente → Cancelado |
| Análise (fase 6) | Pendente de análise → Aprovada e contabilizada ou Rejeitada/Expirada com liberação da reserva |

Estados transitórios podem ser somente internos à transação; não persistir "Recebida" sem política de recuperação. A decisão de reservar saldo só entra com o fluxo de análise na fase 6.

## Idempotência e concorrência

Para depósito, transferência e estorno, exigir `Idempotency-Key` (UUID fornecido pelo solicitante). Escopo único: sujeito autenticado + tipo de operação + chave. Persistir hash de payload canônico, resultado final e referência da operação na mesma transação da contabilização. Repetição equivalente retorna a mesma operação e comprovante; mesma chave com payload diferente retorna 409. Requisições simultâneas com a mesma chave aguardam/competem na restrição única; nenhuma pode executar de novo após a primeira concluir. Falhas antes do commit não deixam efeito financeiro nem resultado de sucesso. Política de respostas de rejeição e prazo de retenção será fechada ao implementar; retenção não pode permitir duplicação tardia inadvertida.

Locks de contas são adquiridos em ordem crescente do UUID, incluindo origem e destino. Iniciar com READ COMMITTED e SELECT FOR UPDATE das linhas estáveis antes da leitura de saldo. Retry limitado apenas para falhas transacionais reconhecidas, com nova transação e a **mesma** chave. Não repetir automaticamente erros de negócio.

## Contratos HTTP iniciais

Prefixo `/api/v1`, JSON UTF-8, timestamps ISO 8601 com offset, valores monetários em string decimal (exemplo: `"10.00"`). Erros seguem Problem Details com `type`, `title`, `status`, `detail` e `instance`; validação indica campos sem ecoar segredos. IDs são UUIDs. Paginação tem tamanho máximo e ordenação estável por instante e ID.

| Rota | Papel | Resultado |
| --- | --- | --- |
| POST /auth/register, /auth/login, /auth/refresh, /auth/logout | Público ou autenticado conforme ação | Cadastro, tokens e revogação |
| POST /accounts; GET /accounts/me | CLIENTE | Abre conta; dados da própria conta |
| GET /accounts/me/balance; GET /accounts/me/statement | CLIENTE | Saldos e extrato paginado |
| POST /pix-keys; GET /pix-keys/me | CLIENTE | Cria e lista chaves próprias |
| POST /transfers | CLIENTE | Chave destino, valor, descrição; cabeçalho Idempotency-Key; comprovante |
| GET /transfers/{id} | Titular ou papel autorizado | Operação e comprovante, com checagem de recurso |
| POST /admin/simulated-deposits | GERENTE | Conta destino, valor e justificativa; Idempotency-Key |
| POST /admin/transfers/{id}/reversal | GERENTE | Motivo e Idempotency-Key; estorno integral único |

Exemplos: transferência `{"destinationKey":"550e8400-e29b-41d4-a716-446655440000","amount":"25.00","description":"Teste"}`; resposta contém `id`, `status`, `amount`, `createdAt`, `sourceAccountId`, `destinationAccountId`. 400 para dados inválidos, 401 não autenticado, 403 sem permissão, 404 recurso não visível/inexistente, 409 chave conflitante/estado incompatível, 422 saldo ou limite insuficiente. Definir mensagem de retry e 5xx transacionais na implementação, preservando o resultado idempotente após commit.

## Esquema conceitual mínimo

- `users`: id, identificador de login único, hash de senha, papéis, estado.
- `refresh_tokens`: id, user_id, family_id, hash único, expiração, consumo, revogação.
- `accounts`: id, owner_id, ledger_account_id, status, created_at; unicidade de conta ativa por titular.
- `ledger_accounts`: id, tipo, status.
- `operations`: id, tipo, status, origin_account_id opcional, destination_account_id opcional, amount, reversal_of opcional, created_at; referência única para estorno integral.
- `postings`: id, operation_id, ledger_account_id, lado DEBIT/CREDIT, amount positivo, created_at; índice por conta e ordenação de extrato.
- `idempotency_records`: sujeito, tipo, chave, payload_hash, operation_id, resultado, created_at; unicidade do escopo.
- `pix_keys`: chave normalizada única, account_id, created_at, removed_at; não reutilizar chave removida.
- `audit_events`: id, ator, ação, recurso, resultado, instante, correlação, metadados sem credenciais.

Migrations determinam PK/FK, NOT NULL, CHECK, índices e regras de integridade. Não depender de `ddl-auto` para gerar esquema. Triggers de balanceamento devem validar operações **contabilizadas** no commit e impedir escrita fora do caminho controlado.

## Validação desta fase

Antes da fase 1, revisar uma operação de cada tipo com os sinais contábeis acima; verificar que transferência conserva a soma dos saldos de clientes e depósito tem contrapartida. Validar estados contra as rotas, permissões por recurso e tratamento de retry. A prova automatizada virá com as migrations e testes de integração das fases 1–3. Pontos abertos (TTL de tokens, retenção de idempotência e política de depósito administrativo) devem ser fechados antes de expor a aplicação fora do ambiente local.
