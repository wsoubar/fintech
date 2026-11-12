# Fintech

Banco digital didático com valores fictícios e chaves Pix internas. Plano em [docs/plano-desenvolvimento.md](docs/plano-desenvolvimento.md).

## Executar localmente

Requer Java 25, Maven e Docker. Configure `APP_JWT_SECRET_BASE64` com uma chave aleatória de pelo menos 32 bytes codificada em Base64 (por exemplo, `openssl rand -base64 32`) e exporte-a no ambiente antes de iniciar a aplicação. Nunca versione essa chave. Para subir banco e API juntos, execute `docker compose up -d --build` e consulte `http://localhost:8080/actuator/health`. Alternativamente, execute `docker compose up -d db` e `mvn spring-boot:run` na máquina. O Actuator responde em `/actuator/health`. Execute `mvn verify` para testes com PostgreSQL via Testcontainers.

A senha padrão do Compose é apenas para desenvolvimento local; defina `DB_PASSWORD` fora desse ambiente. Cadastro de clientes, login com JWT de 10 minutos, refresh token rotativo (7 dias), logout e abertura/consulta da própria conta estão implementados. A fase 1 foi concluída e validada na CI. Gerente e auditor podem consultar contas por ID; somente cliente abre conta e consulta sua própria conta. Usuários públicos são cadastrados exclusivamente como CLIENTE. Provisionamento seguro de GERENTE e AUDITOR será documentado antes de uso fora dos testes. O logout revoga o refresh token; o access token emitido continua válido até expirar.
