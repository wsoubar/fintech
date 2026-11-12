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

Para a jornada integrada completa, a partir da raiz do repositório:

```sh
cd web
npm ci
npx playwright install chromium
cd ..
bash scripts/verify-frontend.sh
```

Requer Docker Compose com suporte a `!reset`/`!override`, Docker em execução, OpenSSL e curl. O script cria/inicia o projeto exclusivo `fintech-e2e-local`, constrói Spring e Angular/Nginx e executa a jornada no Chromium desktop e celular. Usa `18000` para o frontend e `18080` para a API; banco, Redis e Kafka não publicam portas nesse ambiente. Não execute contra produção. Outro nome exclusivo pode ser informado por `FINTECH_E2E_PROJECT=fintech-e2e-outro`.

O teste cria usuários e contas fictícias e provisiona os papéis administrativos no banco isolado. Valida depósito, estorno, Pix/reenvio idempotente após resposta perdida, extratos/comprovantes, antifraude, limites, execução/cancelamento de agendamentos, renovação de sessão, TOTP e auditoria. O vencimento do agendamento é adiantado no banco de testes para executar o job sem esperar a data futura. O cenário de expiração usa um JWT de teste assinado e expirado; o 401 e a renovação são processados pela API real. Não há respostas financeiras simuladas nessa suíte.

Ao terminar, o script para os containers e preserva volumes/registros para diagnóstico. As chaves geradas só vivem no processo; para reutilizar usuários com TOTP em execuções futuras, forneça as mesmas chaves externamente. A CI inclui `frontend-real`, separado da suíte de navegador com HTTP simulado. Traces de falha contêm somente usuários fictícios, mas podem incluir tokens e códigos desses usuários: trate os artefatos como dados temporários de teste.

## Entrega estática e Compose

Com as variáveis do backend configuradas conforme o README da raiz:

```sh
docker compose up -d --build
```

Abra http://localhost:8088. O serviço `web` constrói `dist/web/browser` e usa Nginx: `/api/` é encaminhado para `app:8080`, e rotas como `/pix` recebem `index.html` como fallback. O frontend e a API usam a mesma origem; nenhum segredo entra no bundle. A API continua disponível em `localhost:8080`. `ng serve` serve apenas ao desenvolvimento. Hospedagem externa e TLS dependem do ambiente escolhido e não foram configurados.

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

A validação integrada e suas limitações estão registradas em [docs/validacao-frontend.md](../docs/validacao-frontend.md). Axe verifica regras WCAG A/AA nos fluxos principais, nos dois temas e tamanhos; a suíte verifica também teclado, foco após navegação e ausência de rolagem horizontal. A avaliação humana com leitor de tela permanece um aceite manual, distinto das verificações automatizadas.
