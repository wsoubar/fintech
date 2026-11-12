# Plano do frontend — Fintech

Data: 12/11/2026. Situação: etapas 1–6 implementadas e validação integrada automatizada local concluída. Aceite humano com leitor de tela e execução remota das alterações desta entrega permanecem separados, conforme o relatório de validação.

## Objetivo

Entregar uma interface web em português do Brasil para o banco didático, consumindo a API existente. Manter visível que os valores são fictícios e o Pix é interno. A primeira entrega cobre a jornada completa do cliente; depois entram gerente e auditor.

## Arquitetura recomendada

- Angular 22 e TypeScript em `web/`, no mesmo repositório, com componentes standalone e renderização no cliente. Framework escolhido pelo usuário; a aplicação autenticada não requer SSR.
- Angular Router para rotas carregadas sob demanda, HttpClient com interceptor funcional, Signals para estado e Signal Forms para formulários. CSS com variáveis para o tema; sem biblioteca adicional de estado.
- Cliente HTTP centralizado e tipos aderentes ao OpenAPI. Definir versões compatíveis e fixá-las no lockfile durante a implementação.
- Proxy `/api` no desenvolvimento e mesma origem na entrega, com proxy reverso para Spring. Não ampliar CORS sem necessidade. Apenas configuração pública no bundle; nunca incluir segredos JWT/MFA ou credenciais de banco.
- Organização por funcionalidades: autenticação, conta, extrato, Pix, agendamentos, limites, segurança, gerência e auditoria; componentes compartilhados apenas quando houver reutilização concreta.

## Direção visual e navegação

Tema claro branco/cinza/azul e escuro grafite/azul, tipografia legível e espaçamento consistente. Desktop com menu lateral e cabeçalho compacto; celular com navegação adaptada e ações principais acessíveis. Evitar verde dominante e gráficos sem dados disponíveis na API.

Cliente: Início, Extrato, Pix, Agendamentos, Limites e Segurança. Gerente: Depósitos, Limites e Análise de transferências. Auditor: Eventos, Consulta de conta/operação e Solicitações de limite, sempre sem ações de escrita.

Valores em BRL; datas com fuso indicado. Nos novos fluxos, consultas e revisão mostram UTC, e agendamentos recebem offset explícito (padrão -03:00 para Brasília). Distinguir saldo contábil, reservado e disponível. Toda tela deve ter estados de carregamento, vazio, erro, acesso negado e sessão expirada.

## Etapas e critérios de aceite

### 1 — Fundação e sessão

Criar estrutura, navegação responsiva, componentes de formulário, mensagens e cliente HTTP. Implementar cadastro, login, fator TOTP/código de recuperação, logout e abertura de conta separada do cadastro.

Guardar access e refresh tokens somente em memória na primeira entrega; recarregar a página exige login. Serializar a renovação: várias respostas 401 devem compartilhar uma única chamada de refresh, pois o token é rotativo. Não repetir operações de escrita automaticamente após falha de rede. O papel do JWT orienta menus; a API continua responsável por autorizar cada operação.

Aceite: cliente novo cadastra, autentica, abre e consulta a própria conta; renovação concorrente e sessão expirada são tratadas; nenhum token aparece em URL, logs ou armazenamento persistente do navegador.

### 2 — Conta e extrato

Mostrar conta, saldo contábil/reservado/disponível, extrato paginado e detalhe de operação. Preservar ordenação e paginação da API. Exibir informações realmente retornadas, sem inventar nome, perfil ou histórico agregado.

Aceite: um depósito feito por gerente aparece no saldo e no extrato; o comprovante abre; estados vazios e falhas de consulta são utilizáveis.

### 3 — Pix interno

Criar/listar/copiar chave, resolver destinatário, informar valor e descrição, revisar e confirmar. Mostrar destinatário e valor antes do envio. Distinguir transferência concluída, aguardando análise, rejeitada e expirada; reserva não deve parecer pagamento liquidado.

Gerar um UUID por intenção de transferência; conservar chave e payload para retry da mesma intenção e criar outra chave somente para uma nova operação. Impedir duplo envio. Em resposta perdida, preservar a intenção em memória e oferecer repetição explícita com a mesma chave; não presumir falha nem sucesso. Avisar que recarregar perde esse contexto e orientar conferência no extrato antes de tentar novamente.

Aceite: jornada com dois clientes, transferência e repetição geram uma movimentação; saldo insuficiente, limite, 409, 503 e análise manual possuem mensagens específicas. Não usar ponto flutuante para cálculos monetários: enviar string decimal validada com até duas casas.

### 4 — Agendamentos, limites e segurança

Listar/criar/consultar/cancelar agendamentos, converter data local para instante com offset correto e informar que não há reserva na criação. Representar PENDING, REVIEW, COMPLETED, FAILED e CANCELLED. Cancelamento só quando permitido pelo backend.

Solicitar aumento de limites e acompanhar decisões. Ativar TOTP com confirmação e apresentar os códigos de recuperação retornados para guarda pelo usuário, sem persistir segredos. Não oferecer redefinição de senha por e-mail: esse fluxo não existe na API atual.

Aceite: agendamento pode ser acompanhado até seu resultado; conflitos de cancelamento são tratados; solicitação de limite e ativação TOTP funcionam com a API real.

### 5 — Gerência e auditoria

Gerente: depósito fictício, estorno integral, decisões de limite e casos antifraude com motivo obrigatório. Depósito e estorno seguem o mesmo tratamento de idempotência do Pix. Habilitação em `fraud_reviewers` continua necessária, além do papel GERENTE.

Auditor: consulta de eventos por correlação e limite de resultados, conta/operação por ID e solicitações de limite. Não apresentar catálogo de clientes ou busca global de contas sem endpoint correspondente. Prometheus e Grafana continuam ferramentas operacionais separadas.

Aceite: cliente, gerente habilitado/não habilitado e auditor cumprem a matriz de permissões; decisões atualizam as consultas afetadas; auditor não possui controles de escrita.

### 6 — Validação e entrega

Adicionar build, checagem de tipos, lint e testes do frontend à CI sem enfraquecer os gates Java existentes. Testar com Vitest/TestBed os comportamentos críticos e com Playwright as jornadas integradas à API real, usando contas fictícias provisionadas exclusivamente no ambiente de testes.

Validar teclado, foco, labels, contraste, leitores de tela nos fluxos principais, larguras de celular/desktop e os dois temas. Verificar requisições reais, banco e respostas nos cenários financeiros; mocks não comprovam consistência. Preparar build estático, proxy de mesma origem, fallback das rotas e instruções locais em Compose/README.

Aceite final: cadastro → login → abertura → depósito pelo gerente → Pix → extratos/comprovante dos dois clientes; também renovação, logout, TOTP, agendamento, análise manual e auditoria. Build e testes passam na CI; registrar separadamente validação automatizada, inspeção visual e limitações remanescentes.

## Dependências e limites da API

- Não há endpoint de sessão/perfil nem de capacidades do gerente: usar as claims disponíveis para navegação e tratar 403 na análise de fraude; considerar endpoint de capacidades apenas se a experiência justificar.
- A criação de agendamento não aceita chave de idempotência. Bloquear clique repetido não resolve resposta perdida: não repetir automaticamente; consultar listagem antes de qualquer nova tentativa. Idempotência no backend é evolução recomendada antes de ampliar esse fluxo.
- O cliente consulta transferência ou caso antifraude por `GET /api/v1/transfers/{id}`. Após aprovação, o recibo pode retornar o ID da operação liquidada. Não tratar ID de caso como ID de operação. A interface usa atualização manual.
- Casos antifraude têm teto de 100 itens; auditoria aceita correlação e limite até 100. Informar o recorte na UI; paginação e filtros históricos completos dependem de mudanças no backend.
- Sessão persistente exigiria projeto próprio de cookies HttpOnly/Secure, proteção CSRF e adaptação do backend ou BFF. Não armazenar refresh token em localStorage como atalho.
- Confirmar durante a etapa 1 os esquemas reais do OpenAPI, os erros HTTP e o provisionamento de usuários de teste. Eventuais mudanças no backend devem ser pequenas, justificadas e testadas.

## Fora do escopo

Pix real, dinheiro real, cartão, rendimento, redefinição de senha por e-mail, cadastro público de gerente/auditor, gestão de usuários, aplicativo nativo e publicação externa. Essas extensões permanecem fora do escopo. A implementação do frontend Angular foi autorizada posteriormente pelo usuário.

## Ordem recomendada

Executar etapas 1–3 como primeiro marco demonstrável do cliente; seguir com 4, 5 e 6, validando cada fluxo desde sua implementação. Não iniciar todas as telas simultaneamente. Publicação e escolha do ambiente externo serão definidas em tarefa específica.

## Entrega inicial — implementação

Criados cadastro, login com fator TOTP/recuperação opcional, logout, guard de sessão, renovação concorrente, abertura/consulta da própria conta e consulta dos três saldos. Incluídos temas claro/escuro e navegação responsiva. As ferramentas de gerente e auditor foram adicionadas na entrega das etapas 4 e 5.

As telas das etapas 2 e 3 e as funcionalidades das etapas 4 e 5 foram implementadas nas entregas descritas abaixo. A validação integrada com backend real foi concluída na etapa 6; consulte `web/README.md` para execução e `validacao-frontend.md` para resultados e limitações. A CI inclui verificações Angular e testes de navegador simulados e reais.

## Entrega de extrato e Pix interno

Implementadas telas protegidas para CLIENTE: extrato paginado, filtros de movimento/tipo limitados à página, comprovantes, criação/listagem de chave aleatória, consulta do destino, revisão e confirmação de Pix interno. A API não oferece nome do titular, remoção de chave ou filtro global de período; esses controles não foram inventados na interface.

Valores usam strings decimais e formatação sem perda de centavos. O mesmo corpo e UUID de idempotência são preservados em resultado incerto, inclusive durante navegação. Reenvio somente explícito, edição bloqueada enquanto houver incerteza e limpeza ao encerrar a sessão. Resultado AWAITING_REVIEW aparece como saldo reservado, com consulta manual do caso e distinção da operação liquidada. A memória não sobrevive a recarregamento.

Testes unitários e de navegador cobrem paginação/filtros/comprovante, normalização monetária, resposta perdida, reenvio idempotente, clique duplicado, própria conta e transição de caso antifraude para operação. Nesta entrega, os testes de navegador utilizavam API simulada. A integração real foi acrescentada na etapa 6, e a CI do commit que reúne as etapas 4 e 5 foi aprovada.

## Entrega das etapas 4 e 5 — agendamentos, segurança e perfis administrativos

- Agendamentos: criação com consulta do destinatário e revisão, listagem até 100 itens, consulta por UUID, atualização manual e cancelamento de PENDING. A data local é combinada com offset UTC explícito (padrão -03:00), validada e enviada como instante ISO UTC; a revisão informa o instante UTC. Todos os estados, IDs de operação/caso e motivo de falha são apresentados. Não há reserva na criação. Falha ambígua bloqueia novas criações durante a sessão, inclusive ao navegar: a API não suporta retry idempotente. Consultas continuam disponíveis; o bloqueio não é removido por uma listagem parcial.
- Limites: cliente solicita aumento e acompanha decisões; gerente consulta e decide com motivo obrigatório; auditor consulta sem ações de escrita. Até 100 registros. Os valores atuais não são retornados pela API de contas, portanto não são inferidos a partir de solicitações antigas. A API continua validando os limites vigentes. Falha ambígua de criação bloqueia novo envio nesta sessão; decisões com resultado incerto exigem atualizar a consulta.
- Segurança: início TOTP com senha/fator atual, segredo para inclusão manual no autenticador, confirmação por seis dígitos e códigos de recuperação exibidos uma única vez, somente em memória. Guarda de rota evita perder códigos por navegação antes da confirmação do usuário. Após guardá-los, encerra sessão e exige login, pois a API revoga refresh tokens. Confirmação com resposta perdida não é repetida: orientar login com autenticador e reconfiguração para gerar novos códigos. Não há QR externo, persistência dos segredos, desativação ou redefinição por e-mail.
- Gerente: consulta conta/operação por UUID; depósito fictício e estorno integral com revisão, chave de idempotência e corpo preservados durante navegação/reenvio explícito; consultas afetadas por decisões são atualizadas. Análise antifraude com motivo obrigatório, teto de 100 casos e tratamento específico de 403 para ausência de habilitação em `fraud_reviewers`. Aprovação diferencia caso e operação liquidada.
- Auditor: eventos por correlação UUID e limite de 1–100, consultas de conta/operação por UUID e solicitações de limite em leitura. Guardas e menus por papel; autorização efetiva permanece no backend. Sem catálogo global de clientes.

A listagem antifraude passou a retornar `amount` como string decimal para preservar centavos e grandes valores no JavaScript, alinhada aos demais recibos. `rules` permanece string, conforme o contrato existente. Incluído teste de integração desse contrato.

Validação local: build Angular, tipos, formatação, 26 testes Vitest/TestBed, 12 execuções Playwright (desktop/celular com HTTP simulado) e `mvn -B verify` com 76 testes Java aprovados, incluindo integrações com serviços reais em containers. Revisão visual dos novos fluxos em desktop/celular e temas claro/escuro. À época dessa entrega, navegador com Spring real, teste humano de TOTP, leitores de tela e CI remota estavam pendentes. Na etapa 6 foi validada a jornada real automatizada e confirmada a CI do commit publicado pelo usuário. Leitor de tela e autenticador externo permanecem como aceite humano; hospedagem externa está fora do escopo. O usuário realizou o commit/push das etapas 4 e 5 posteriormente.

## Entrega da etapa 6 — validação integrada e execução local

O frontend passou a ser servido por Nginx no Compose, com build em múltiplos estágios, proxy `/api/` e fallback das rotas. A jornada real Playwright utiliza esse build estático, a API Spring e PostgreSQL/Redis/Kafka exclusivos de testes. O script `scripts/verify-frontend.sh` prepara e para o ambiente, sem remover volumes.

A jornada cobre dois clientes, gerente habilitado/não habilitado e auditor; depósito/estorno, Pix e resposta perdida com retry idempotente, extratos/comprovantes, decisão antifraude, limites, agendamento cancelado e executado, TOTP/códigos de recuperação, expiração/renovação e logout. Confere valores e quantidade de operações no banco. Foram adicionados Axe e checagem TypeScript dos testes, além de foco no conteúdo após mudança de rota. Corrigido contraste dos botões no tema escuro.

Os registros acima descrevem o histórico de cada entrega. A situação atual e as evidências estão em [validacao-frontend.md](validacao-frontend.md). A CI do commit `1d42cf8` foi consultada e terminou com sucesso; o novo job `frontend-real` será executado remotamente após publicar esta alteração. Nenhum commit/push feito nesta etapa. Hospedagem externa permanece fora do escopo.
