package br.com.wsoubar.fintech;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityIntegrationTest {
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    static { postgres.start(); }
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http = HttpClient.newHttpClient();
    final ObjectMapper json = new ObjectMapper();

    record Result(int status, String body) {}
    Result request(String method, String path, String body, String access) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json");
        if (access != null) builder.header("Authorization", "Bearer " + access);
        var req = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        var response = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new Result(response.statusCode(), response.body());
    }

    @Test
    void registerLoginRotateRevokeAndOwnAccount() throws Exception {
        String login = UUID.randomUUID() + "@example.test";
        assertThat(request("GET", "/api/v1/accounts/me", null, null).status()).isEqualTo(401);
        assertThat(request("POST", "/api/v1/auth/register",
            json.writeValueAsString(Map.of("login", login, "password", "safe-password-123")), null).status()).isEqualTo(201);
        assertThat(request("POST", "/api/v1/auth/register",
            json.writeValueAsString(Map.of("login", login, "password", "safe-password-123")), null).status()).isEqualTo(409);
        var loginResponse = request("POST", "/api/v1/auth/login",
            json.writeValueAsString(Map.of("login", login, "password", "safe-password-123")), null);
        assertThat(loginResponse.status()).isEqualTo(200);
        var tokens = json.readTree(loginResponse.body());
        String access = tokens.get("accessToken").asText();
        String refresh = tokens.get("refreshToken").asText();
        assertThat(request("POST", "/api/v1/accounts", "{}", access).status()).isEqualTo(201);
        assertThat(request("GET", "/api/v1/accounts/me", null, access).status()).isEqualTo(200);
        assertThat(request("POST", "/api/v1/accounts", "{}", access).status()).isEqualTo(409);
        var rotated = request("POST", "/api/v1/auth/refresh",
            json.writeValueAsString(Map.of("refreshToken", refresh)), null);
        assertThat(rotated.status()).isEqualTo(200);
        String next = json.readTree(rotated.body()).get("refreshToken").asText();
        assertThat(request("POST", "/api/v1/auth/refresh",
            json.writeValueAsString(Map.of("refreshToken", refresh)), null).status()).isEqualTo(401);
        assertThat(request("POST", "/api/v1/auth/refresh",
            json.writeValueAsString(Map.of("refreshToken", next)), null).status()).isEqualTo(401);
        String other = UUID.randomUUID() + "@example.test";
        assertThat(request("POST", "/api/v1/auth/register",
            json.writeValueAsString(Map.of("login", other, "password", "another-password-123")), null).status()).isEqualTo(201);
        var otherLogin = request("POST", "/api/v1/auth/login",
            json.writeValueAsString(Map.of("login", other, "password", "another-password-123")), null);
        String otherAccess = json.readTree(otherLogin.body()).get("accessToken").asText();
        assertThat(request("GET", "/api/v1/accounts/me", null, otherAccess).status()).isEqualTo(404);
        var otherAccount = request("POST", "/api/v1/accounts", "{}", otherAccess);
        assertThat(otherAccount.status()).isEqualTo(201);
        assertThat(json.readTree(otherAccount.body()).get("id").asText())
            .isNotEqualTo(json.readTree(request("GET", "/api/v1/accounts/me", null, access).body()).get("id").asText());
        String otherRefresh = json.readTree(otherLogin.body()).get("refreshToken").asText();
        assertThat(request("POST", "/api/v1/auth/logout",
            json.writeValueAsString(Map.of("refreshToken", otherRefresh)), otherAccess).status()).isEqualTo(204);
        assertThat(request("POST", "/api/v1/auth/refresh",
            json.writeValueAsString(Map.of("refreshToken", otherRefresh)), null).status()).isEqualTo(401);
    }

    @Test
    void roleMatrixOwnershipAndProblemDetails() throws Exception {
        String client = UUID.randomUUID() + "@example.test";
        String other = UUID.randomUUID() + "@example.test";
        String manager = UUID.randomUUID() + "@example.test";
        String auditor = UUID.randomUUID() + "@example.test";
        for (String login : new String[]{client, other, manager, auditor}) {
            assertThat(request("POST", "/api/v1/auth/register",
                json.writeValueAsString(Map.of("login", login, "password", "safe-password-123")), null).status())
                .isEqualTo(201);
        }
        jdbc.update("update app_users set role='GERENTE' where login=?", manager);
        jdbc.update("update app_users set role='AUDITOR' where login=?", auditor);
        String clientToken = loginToken(client);
        String otherToken = loginToken(other);
        String managerToken = loginToken(manager);
        String auditorToken = loginToken(auditor);
        var created = request("POST", "/api/v1/accounts", "{}", clientToken);
        assertThat(created.status()).isEqualTo(201);
        String id = json.readTree(created.body()).get("id").asText();
        assertThat(request("GET", "/api/v1/accounts/" + id, null, clientToken).status()).isEqualTo(200);
        assertThat(request("GET", "/api/v1/accounts/" + id, null, otherToken).status()).isEqualTo(404);
        assertThat(request("GET", "/api/v1/accounts/" + id, null, managerToken).status()).isEqualTo(200);
        assertThat(request("GET", "/api/v1/accounts/" + id, null, auditorToken).status()).isEqualTo(200);
        assertThat(request("POST", "/api/v1/accounts", "{}", auditorToken).status()).isEqualTo(403);
        assertThat(request("POST", "/api/v1/accounts", "{}", managerToken).status()).isEqualTo(403);
        var invalid = request("POST", "/api/v1/auth/register",
            json.writeValueAsString(Map.of("login", "bad", "password", "short")), null);
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(json.readTree(invalid.body()).get("status").asInt()).isEqualTo(400);
        assertThat(invalid.body()).doesNotContain("short");
    }

    String loginToken(String login) throws Exception {
        var response = request("POST", "/api/v1/auth/login",
            json.writeValueAsString(Map.of("login", login, "password", "safe-password-123")), null);
        assertThat(response.status()).isEqualTo(200);
        return json.readTree(response.body()).get("accessToken").asText();
    }
}
