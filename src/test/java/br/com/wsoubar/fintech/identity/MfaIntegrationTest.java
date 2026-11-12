package br.com.wsoubar.fintech.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MfaIntegrationTest {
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
    @Autowired TransactionTemplate transactions;
    final HttpClient http = HttpClient.newHttpClient();
    final ObjectMapper json = new ObjectMapper();

    record Result(int status, String body) {}
    Result request(String method, String path, String body, String access) throws Exception {
        return request(method,path,body,access,null);
    }
    Result request(String method, String path, String body, String access, UUID key) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json");
        if (access != null) builder.header("Authorization", "Bearer " + access);
        if (key != null) builder.header("Idempotency-Key", key.toString());
        var req = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        var response = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new Result(response.statusCode(), response.body());
    }


    @Test
    void enrollmentRevokesRefreshAndFactorsCannotBeReused() throws Exception {
        String login=UUID.randomUUID()+"@example.test";
        String password="safe-password-123";
        String credentials=json.writeValueAsString(Map.of("login",login,"password",password));
        assertThat(request("POST","/api/v1/auth/register",credentials,null).status()).isEqualTo(201);
        var issued=json.readTree(request("POST","/api/v1/auth/login",credentials,null).body());
        String access=issued.path("accessToken").asText();
        String refresh=issued.path("refreshToken").asText();
        var setup=request("POST","/api/v1/auth/totp/start",json.writeValueAsString(Map.of("password",password)),access);
        assertThat(setup.status()).as(setup.body()).isEqualTo(200);
        String secret=json.readTree(setup.body()).path("secret").asText();
        byte[] bytes=decode(secret);
        long step=java.time.Instant.now().getEpochSecond()/30;
        var confirm=request("POST","/api/v1/auth/totp/confirm",json.writeValueAsString(Map.of("code",Totp.code(bytes,step))),access);
        assertThat(confirm.status()).as(confirm.body()).isEqualTo(200);
        var codes=json.readTree(confirm.body()).path("recoveryCodes");
        assertThat(codes.size()).isEqualTo(8);
        assertThat(jdbc.queryForObject("select totp_secret from app_users where login=?",String.class,login))
            .doesNotContain(secret);
        assertThat(request("POST","/api/v1/auth/refresh",json.writeValueAsString(Map.of("refreshToken",refresh)),null).status()).isEqualTo(401);
        assertThat(request("POST","/api/v1/auth/login",credentials,null).status()).isEqualTo(401);
        String totp=json.writeValueAsString(Map.of("login",login,"password",password,"factor",Totp.code(bytes,step+1)));
        assertThat(request("POST","/api/v1/auth/login",totp,null).status()).isEqualTo(200);
        assertThat(request("POST","/api/v1/auth/login",totp,null).status()).isEqualTo(401);
        String recovery=json.writeValueAsString(Map.of("login",login,"password",password,"factor",codes.get(0).asText()));
        assertThat(request("POST","/api/v1/auth/login",recovery,null).status()).isEqualTo(200);
        assertThat(request("POST","/api/v1/auth/login",recovery,null).status()).isEqualTo(401);
    }

    @Test
    void matchesRfc6238Sha1VectorAt59Seconds() {
        assertThat(Totp.code("12345678901234567890".getBytes(StandardCharsets.US_ASCII),1)).isEqualTo("287082");
    }

    private static byte[] decode(String input) {
        var bytes=new java.io.ByteArrayOutputStream();
        int buffer=0,bits=0;
        for(char letter:input.toCharArray()) {
            buffer=(buffer<<5)|"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(letter);
            bits+=5;
            if(bits>=8) {
                bits-=8;
                bytes.write(buffer>>bits);
            }
        }
        return bytes.toByteArray();
    }
}
