# Guia de estudo da aplicação Fintech

## Objetivo

Usar a aplicação para entender como cada parte funciona, quais funcionalidades foram implementadas e como frontend, backend, banco de dados e infraestrutura se relacionam.

A proposta é estudar por jornada, acompanhando o caminho da tela até o banco. Assim, cada implementação fica conectada ao problema que resolve. O projeto é um banco didático: os valores são fictícios e o Pix é exclusivamente interno.

## Sequência sugerida

1. **Cadastro e abertura de conta:** acompanhar Angular → requisição HTTP → controller → serviço → PostgreSQL. Entender por que acesso e conta bancária são separados.
2. **Login e sessão:** estudar senha, JWT, refresh token rotativo, interceptor, guards e logout. Distinguir a navegação orientada pelo papel no frontend da autorização efetiva no backend.
3. **Depósito e extrato:** entender valores monetários, transações e lançamentos contábeis. Investigar como o saldo é calculado e como depósitos e estornos aparecem no extrato.
4. **Pix interno:** acompanhar consulta do destino, revisão, confirmação, idempotência, concorrência e tratamento de resposta perdida.
5. **Antifraude e limites:** estudar reserva de saldo, permissões, solicitações de aumento de limite e decisões do gerente.
6. **Agendamentos e eventos:** entender execução em segundo plano, outbox e Kafka. Distinguir agendar uma transferência de executá-la e liquidá-la.
7. **Segurança e operação:** explorar TOTP, códigos de recuperação, auditoria, Redis, observabilidade e recuperação do ambiente.
8. **Testes e entrega:** relacionar testes unitários, testes de integração, Playwright, Docker e CI aos comportamentos que cada camada consegue comprovar.

## Como estudar cada jornada

Para cada jornada, responder:

- Onde ela começa na interface?
- Quais arquivos, componentes e serviços participam?
- Qual requisição HTTP é enviada e qual resposta é esperada?
- Quais regras de negócio e permissões são verificadas?
- O que é gravado no banco e em qual transação?
- O que pode falhar e como o resultado é apresentado ao usuário?
- Quais testes comprovam o comportamento e quais são suas limitações?

Registrar o fluxo com os arquivos reais do projeto, diagramas e exercícios pequenos. Ler primeiro o comportamento existente e seus testes; depois experimentar alterações delimitadas em ambiente local de estudo.

## Desenvolvimento deste material

Este documento registra a orientação inicial e a ordem de estudo. Os capítulos detalhados, com referências aos arquivos, diagramas e exercícios, ainda serão elaborados conforme o avanço do estudo.

A documentação operacional explica como executar a aplicação. O material desta pasta deve explicar seu funcionamento interno e as decisões de implementação.

## Documentos de apoio

- [README do projeto](../../README.md): execução local e visão geral.
- [README do frontend](../../web/README.md): Angular, execução e testes de navegador.
- [Plano de desenvolvimento](../plano-desenvolvimento.md): escopo e etapas do projeto.
- [Plano do frontend](../plano-frontend.md): jornadas e decisões da interface.
- [Validação do frontend](../validacao-frontend.md): cenários testados, evidências e limitações.
