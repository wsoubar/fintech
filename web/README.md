# Frontend Fintech

SPA Angular 22, componentes standalone, Signals, Signal Forms e HttpClient. Interface em português do Brasil. Valores fictícios e Pix exclusivamente interno.

## Executar

Use Node compatível (`^22.22.3`, `^24.15.0` ou `^26.0.0`) e npm. A CI usa Node 24.15.0; o lockfile mantém as versões resolvidas.

```sh
cd web
npm ci
npm start
```

Abra http://localhost:4200. O backend Spring precisa estar em http://127.0.0.1:8080, conforme o README da raiz. `proxy.conf.json` encaminha `/api/**` sem mudar CORS. Não configure chaves JWT, credenciais de banco ou segredos MFA no frontend.

## Escopo atual

- Cadastro de CLIENTE (senha de 12–128 caracteres), separado da abertura de conta.
- Login e fator TOTP ou código de recuperação opcional; mostrar/ocultar senha.
- Rotas protegidas, logout e renovação única compartilhada entre requisições concorrentes. Tokens somente em memória; recarregar exige login. Guards e claims orientam a interface; a API continua autorizando cada ação.
- Abertura/consulta da própria conta e saldos contábil, reservado e disponível.
- Extrato paginado (20 registros), filtros por movimento/tipo na página atual e comprovantes por operação.
- Criação/listagem de chave aleatória, consulta do destinatário por chave e conta, revisão e confirmação do Pix interno.
- Reenvio explícito com mesmo corpo e Idempotency-Key após resultado incerto; consulta manual de transferência/caso antifraude e distinção entre reserva e liquidação.
- Erros, carregamento, conta ainda não aberta, reconciliação após resposta perdida na abertura e temas claro/escuro responsivos.

A abertura não é repetida automaticamente após falha de rede. O frontend consulta a conta antes de permitir uma nova tentativa. Sessão persistente continua fora desta entrega. Agendamentos, limites, ativação TOTP, gerência e auditoria estão disponíveis conforme o papel da sessão.

## Verificar

```sh
npm run typecheck
npm run check:format
npm test -- --watch=false
npm run build
npx playwright install chromium
npm run test:e2e
```

Vitest/TestBed cobre renovação concorrente, falha/expiração de sessão, isolamento de credenciais, logout, permissões de navegação, ausência de retry de escrita em erro de rede e reconciliação de abertura. Os testes Playwright padrão usam respostas HTTP simuladas e verificam interações desktop/celular; não comprovam integração com banco ou API real.

Com backend real disponível e isolado para testes, execute:

```sh
FINTECH_E2E_REAL=1 npm run test:e2e:real
```

Esse teste cria um cliente e uma conta fictícia, lê os saldos e confirma logout. Os registros permanecem no banco: não execute contra produção. Não provisiona gerente, não faz depósitos nem valida transferências. A CI padrão executa somente a suíte simulada; a suíte real é opcional e separada.

## Entrega estática

`npm run build` gera `dist/web/browser`. Em publicação futura, o servidor deve encaminhar `/api/**` para Spring e oferecer `index.html` como fallback das rotas Angular. `ng serve` e seu proxy servem apenas ao desenvolvimento. Esta entrega não configura hospedagem nem altera a imagem Docker do backend.

## Extrato e Pix interno

O extrato não oferece filtros globais de período nem total de páginas na API. Os filtros visíveis atuam somente na página carregada. Os comprovantes exibem os dados da operação disponíveis no backend.

A API possui apenas criação/listagem de chave aleatória, sem exclusão nem nome do destinatário. A revisão identifica o destino por conta e chave. Valores são normalizados como strings decimais, sem cálculos em ponto flutuante.

Uma transferência com resposta incerta mantém sua intenção e chave de idempotência em memória durante a navegação. O reenvio é explícito e preserva os dados; edição fica bloqueada até resolução. Não recarregue a página nesse estado: a memória é perdida. Ao sair ou expirar a sessão, os dados financeiros em memória são limpos.

AWAITING_REVIEW significa reserva para análise, sem liquidação. Guarde o identificador do caso e use a consulta manual; a aprovação pode retornar outro identificador, agora da operação. O último resultado é preservado durante a navegação da sessão. Não há polling automático.

## Agendamentos, limites, TOTP e administração

Cliente: menu Agendamentos para criar/revisar/listar/consultar/cancelar; Limites para solicitar aumento e acompanhar decisões. Os agendamentos usam data/hora com offset explícito, padrão `-03:00` (Brasília), convertida para UTC e apresentada na revisão. Nenhum saldo é reservado na criação. Listas de agendamentos e limites têm teto de 100 registros. Sem idempotência de criação na API: resposta perdida bloqueia nova criação durante a sessão; consultar a lista e o ID conhecido, sem reenvio automático. Recarregar perde essa proteção. Limites atuais não são expostos pela API; o backend valida cada pedido.

Segurança (todos os papéis): TOTP com inclusão manual do segredo no autenticador, confirmação e exibição única dos códigos de recuperação, sem armazenamento persistente. A navegação fica bloqueada enquanto os códigos aguardam confirmação de guarda. Depois, a sessão é encerrada para novo login: refresh tokens foram revogados. Não reutilize imediatamente o código TOTP da confirmação. Se a resposta da confirmação se perder, não repetir: autenticar com o aplicativo e reconfigurar para obter novos códigos. A chave e a URI são locais à tela e não usam serviço externo de QR.

Gerente: depósitos fictícios, estorno integral de depósito e consulta conta/operação por ID; limites com decisão e motivo; análise antifraude exige adicionalmente `fraud_reviewers`. Depósito/estorno conservam revisão, corpo e UUID de idempotência em memória durante navegação e reenvio explícito após resultado incerto. O resultado inclui comprovante; consulte também conta/operação. Decisões com resultado incerto exigem nova consulta. A listagem antifraude retorna `amount` em string decimal e `rules` em string.

Auditor: eventos por correlação e limite (1–100), conta/operação por UUID e limites somente em leitura. Não há lista global de clientes. Prometheus/Grafana continuam externos. Os novos horários são apresentados explicitamente em UTC; no agendamento o usuário informa o offset da data escolhida.

Validação desta entrega: 26 testes unitários Angular e 12 execuções de navegador com API simulada; build/tipos/formatação aprovados. Suíte Java completa: 76 testes aprovados com `mvn -B verify`, incluindo integrações em containers. O teste opcional `real.spec.ts` ainda cobre somente a jornada inicial descrita acima; integração completa do navegador com Spring real permanece pendente.
