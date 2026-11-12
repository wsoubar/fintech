# Fintech

Banco digital didático com valores fictícios e chaves Pix internas. Plano em [docs/plano-desenvolvimento.md](docs/plano-desenvolvimento.md).

## Fundação local (fase 1 em andamento)

Requer Java 25, Maven e Docker. Execute `docker compose up -d db`, depois `mvn spring-boot:run`. O Actuator responde em `/actuator/health`. Execute `mvn verify` para testes com PostgreSQL via Testcontainers.

A senha padrão do Compose é apenas para desenvolvimento local; defina `DB_PASSWORD` fora desse ambiente. Cadastro, autenticação e abertura de contas ainda não foram implementados.
