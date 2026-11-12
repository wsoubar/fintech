package br.com.wsoubar.fintech.documentation;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    OpenAPI fintechApi() {
        return new OpenAPI().info(new Info().title("Fintech — API bancária didática").version("v1")
            .description("""
                Valores fictícios. Cadastre um cliente e faça login em Autenticação; informe apenas o
                accessToken em Authorize. As permissões CLIENTE, GERENTE e AUDITOR continuam sendo
                verificadas pelo servidor. O cadastro público cria somente CLIENTE; perfis administrativos
                e habilitação antifraude exigem provisionamento operacional.
                Valores monetários são strings decimais (exemplo: \"10.00\"), positivos, com até duas casas.
                X-Correlation-ID aceita UUID para rastrear a requisição na auditoria; um UUID é gerado se ausente ou inválido.
                """))
            .components(new Components().addSecuritySchemes("bearerAuth", new SecurityScheme()
                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                .description("Access token obtido no login. Informe apenas o token, sem o prefixo Bearer."))
                .addSchemas("ApiProblem", new Schema<>().type("object")
                    .addProperty("type", new StringSchema().example("about:blank"))
                    .addProperty("title", new StringSchema().example("Requisição não concluída"))
                    .addProperty("status", new Schema<Integer>().type("integer").example(409))
                    .addProperty("detail", new StringSchema().example("Chave usada com dados diferentes"))
                    .addProperty("instance", new StringSchema())));
    }

    @Bean
    OperationCustomizer apiContracts() {
        return (operation, handler) -> {
            if (!handler.getBeanType().getPackageName().startsWith("br.com.wsoubar.fintech")) return operation;
            operation.addParametersItem(new Parameter().in("header").name("X-Correlation-ID").required(false)
                .description("UUID opcional para correlação na auditoria. A resposta informa o UUID utilizado.")
                .schema(new StringSchema().format("uuid")));
            operation.getResponses().values().forEach(response -> response.addHeaderObject("X-Correlation-ID",
                new Header().description("UUID utilizado na auditoria desta requisição.").schema(new StringSchema().format("uuid"))));
            operation.getResponses().addApiResponse("400", problem("Dados, parâmetros ou cabeçalhos inválidos."));
            if (operation.getSecurity() != null && !operation.getSecurity().isEmpty()) {
                operation.getResponses().addApiResponse("401", problem("Access token ausente, inválido ou expirado."));
                operation.getResponses().addApiResponse("403", problem("Perfil ou habilitação insuficiente."));
            }
            if (operation.getParameters() != null) {
                operation.getParameters().stream().filter(p -> "Idempotency-Key".equals(p.getName())).forEach(p -> {
                    p.setDescription("UUID obrigatório. Reutilize a mesma chave e o mesmo payload em tentativas da mesma operação. "
                        + "Replay retorna o resultado existente; payload diferente retorna 409. Escopo: usuário e tipo de operação.");
                    p.setExample("81b6dd50-6840-4c40-b14f-8bdc573be8b1");
                    operation.getResponses().addApiResponse("409", problem("Chave reutilizada com dados diferentes ou estado incompatível."));
                    operation.getResponses().addApiResponse("422", problem("Saldo ou limites insuficientes, ou origem igual ao destino."));
                });
            }
            String method = handler.getMethod().getName();
            if (method.equals("login") || method.equals("refresh"))
                operation.getResponses().addApiResponse("401", problem("Credenciais, fator ou refresh token inválido."));
            if (method.equals("transfer")) {
                operation.getResponses().addApiResponse("429", problem("Excesso de tentativas na janela de 60 segundos."));
                operation.getResponses().addApiResponse("503", problem("Verificação antifraude indisponível ou tentativas concorrentes esgotadas. Reenvie com a mesma chave."));
            }
            if (method.equals("cancel") || method.equals("decide") || method.equals("open") || method.equals("register"))
                operation.getResponses().addApiResponse("409", problem("Conflito com o estado atual do recurso."));
            if (operation.getParameters().stream().anyMatch(p -> "path".equals(p.getIn())) || method.equals("me") || method.equals("balance") || method.equals("statement"))
                operation.getResponses().addApiResponse("404", problem("Recurso inexistente ou não visível ao usuário."));
            return operation;
        };
    }

    private static ApiResponse problem(String description) {
        return new ApiResponse().description(description).content(new Content().addMediaType("application/problem+json",
            new MediaType().schema(new Schema<>().$ref("#/components/schemas/ApiProblem"))));
    }
}
