# Validação do frontend Angular

Data: 12/11/2026. Escopo: fase 6 do plano, com valores fictícios e Pix interno.

## Resultado e reprodução

Implementação e validação automatizada local concluídas. O Compose serve o build Angular por Nginx em `http://localhost:8088`, encaminha `/api/` para Spring e oferece fallback das rotas. Não configura hospedagem externa.

A partir da raiz, após `npm ci` e `npx playwright install chromium` em `web/`:

```sh
bash scripts/verify-frontend.sh
```

Requer Docker Compose com `!reset`/`!override`, Docker em execução, OpenSSL, curl e Node compatível. O projeto exclusivo `fintech-e2e-local` usa frontend em `18000`, API em `18080` e serviços de dados sem portas publicadas. As chaves JWT/MFA de teste são geradas no processo, sem gravar segredos no repositório. Containers são parados ao terminar; volumes e registros fictícios permanecem, sem exclusão automática. Não usar banco compartilhado/produção. A suíte é serial por projeto e usa UUIDs novos em cada execução. A sobreposição fixa o banco interno e ignora `APP_DB_URL` externo, e a imagem Spring de testes tem nome próprio para preservar a tag de desenvolvimento.

## Evidências automatizadas

| Verificação | Resultado |
| --- | --- |
| Tipos Angular e TypeScript dos testes/Playwright | Aprovados |
| Formatação de código, testes e configuração Playwright | Aprovada |
| Vitest/TestBed | 26 testes aprovados |
| Build Angular | Aprovado, dentro dos budgets |
| Playwright com HTTP simulado | 12 execuções aprovadas, desktop/celular |
| Playwright com API e serviços reais | 2 jornadas completas aprovadas, desktop/celular |
| Axe WCAG A/AA | Sem violações detectadas nos estados verificados, nos dois temas |
| Shell e diff | `bash -n scripts/verify-frontend.sh` e `git diff --check` aprovados |

A suíte real usa o build estático de produção servido pelo Nginx, não `ng serve`. Faz cadastros pelo navegador e provisiona GERENTE/AUDITOR e habilitação antifraude via SQL exclusivamente no banco de teste, pois não existe cadastro público desses papéis.

Cenários verificados:

- Dois clientes: abertura, chave Pix, depósito pelo gerente, extrato/comprovante e consulta dos saldos. Conferência de valores e quantidade de operações no PostgreSQL.
- Token expirado: um JWT de teste é assinado com a chave exclusiva do ambiente e vencimento passado. A API real devolve 401; o Angular renova e repete a consulta com um token válido. Rotação real, sem resposta de refresh simulada.
- Pix: a primeira requisição é processada pela API real, mas sua resposta é descartada no navegador. O reenvio conserva corpo/chave de idempotência e não duplica a operação.
- Antifraude: gerente sem habilitação recebe 403; após habilitação de teste, decide o caso de frequência com motivo; o cliente consulta a liquidação.
- Limites: cliente solicita e gerente aprova. Auditor tem consulta sem controles de escrita.
- Agendamento: criação e cancelamento; outro agendamento criado pelo navegador é adiantado no banco isolado para o job executar imediatamente. Caso entre em análise, gerente aprova e cliente consulta o resultado final.
- Depósito adicional e estorno integral; saldo final de origem R$ 93,00 e destino R$ 7,00.
- Auditoria: filtro por correlação real, consulta de conta e de comprovante de depósito.
- TOTP: segredo real configurado, código calculado e confirmado, recuperação exibida em memória, login com recovery, rejeição de reutilização e login com novo passo TOTP aceito na janela da API.
- Logout: refresh ativo revogado no servidor, retorno ao login, armazenamento persistente vazio. Ausência de erros JavaScript e de rolagem horizontal nos estados verificados.

Não há respostas financeiras simuladas na suíte real. As duas intervenções de rede acima são falhas controladas para testar expiração e perda de resposta, mantendo o processamento no servidor real. A consistência detalhada do ledger, eventos Kafka e recuperação também é coberta pela suíte Java e scripts existentes.

## Acessibilidade e inspeção visual

Verificados com Axe: conta, Pix, extrato/comprovante, gerência, limites administrativos, agendamentos, auditoria, códigos de recuperação e login, em desktop/celular e temas claro/escuro. A suíte verifica foco em `main` após mudança de rota e o atalho “Ir para o conteúdo” pelo teclado.

Corrigidos botões de tema escuro cujo CSS do componente raiz não alcançava os componentes filhos: a cor de ação agora usa variável herdada com fundo próprio. Reforçados contornos de campos e foco. A inspeção visual também identificou e corrigiu erros de validação indevidos no formulário vazio após um Pix concluído; os testes de navegador verificam a ausência dessas mensagens. Textos de botões primários mantêm contraste mínimo de 4,5:1; contornos/foco usam cores com contraste mínimo de 3:1 contra a superfície correspondente.

Screenshots de Pix e auditoria reais são gerados em `web/test-results/real/`; a suíte simulada usa `web/test-results/mock/`. Os arquivos ficam ignorados no Git. Não são geradas capturas dos segredos TOTP em sucesso.

Axe e inspeção visual não comprovam acessibilidade completa. O uso humano com leitor de tela e autenticador externo permanece como aceite manual; os testes usam Chromium e emulação de celular, sem validação de Safari/Firefox ou dispositivo físico.

## CI e limites da entrega

A CI do commit `1d42cf8` publicado pelo usuário terminou com sucesso: [execução 43307959010](https://github.com/wsoubar/fintech/actions/runs/43307959010). Inclui 76 testes Java e os gates frontend existentes. O backend não foi alterado nesta etapa; a suíte Java não foi reexecutada localmente nesta rodada.

Adicionado o job `frontend-real` para construir o Compose isolado e executar as duas jornadas. Em falha, preserva traces por três dias: eles podem conter tokens/códigos dos usuários fictícios e devem ser tratados como artefatos temporários de teste. A execução remota deste novo job depende de publicar estas alterações; nenhum commit ou push foi feito nesta etapa.

Limitações funcionais existentes permanecem documentadas no plano: criação de agendamentos sem idempotência na API, consultas limitadas a 100 registros, sessão somente em memória e ausência de recuperação de senha por e-mail. Não foram ampliadas APIs nem implementada hospedagem pública.
