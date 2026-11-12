package br.com.wsoubar.fintech;

import br.com.wsoubar.fintech.ledger.LedgerService;
import br.com.wsoubar.fintech.ledger.Money;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Timeout(60)
class TransferIntegrationTest {
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    static { postgres.start(); }
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",postgres::getJdbcUrl);
        registry.add("spring.datasource.username",postgres::getUsername);
        registry.add("spring.datasource.password",postgres::getPassword);
    }
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtEncoder encoder;
    @Autowired LedgerService ledger;
    final ObjectMapper json = new ObjectMapper();
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    UUID manager;
    String managerToken;
    record Client(UUID user, UUID account, UUID ledger, UUID key, String token) {}
    record Result(int status, String body) {}

    @BeforeEach
    void manager() {
        manager = user("GERENTE");
        managerToken = token(manager,"GERENTE");
    }

    UUID user(String role) {
        UUID id=UUID.randomUUID();
        jdbc.update("insert into app_users(id,login,password_hash,role,status) values (?,?,?,?,'ACTIVE')",
            id,id+"@example.test","test-fixture-no-login",role);
        return id;
    }
    String token(UUID id,String role) {
        var claims=JwtClaimsSet.builder().issuer("fintech").subject(id.toString())
            .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(600)).claim("role",role).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
    }
    Client client(String funding) throws Exception {
        UUID user=user("CLIENTE"),account=UUID.randomUUID(),book=UUID.randomUUID();
        jdbc.update("insert into ledger_accounts(id,kind) values (?,'CUSTOMER_LIABILITY')",book);
        jdbc.update("insert into customer_accounts(id,owner_id,ledger_account_id,status) values (?,?,?,'ACTIVE')",
            account,user,book);
        String access=token(user,"CLIENTE");
        Result created=request("POST","/api/v1/pix-keys",null,access,null);
        assertThat(created.status()).as(created.body()).isEqualTo(200);
        UUID key=UUID.fromString(json.readTree(created.body()).path("key").asText());
        if (new BigDecimal(funding).signum()>0)
            ledger.deposit(manager,account,Money.parse(funding),"Saldo inicial de teste",UUID.randomUUID());
        return new Client(user,account,book,key,access);
    }

    Result request(String method,String path,Object body,String token,UUID key) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://localhost:"+port+path))
            .timeout(Duration.ofSeconds(20)).header("Content-Type","application/json");
        if(token!=null) builder.header("Authorization","Bearer "+token);
        if(key!=null) builder.header("Idempotency-Key",key.toString());
        var req=builder.method(method,body==null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var result=http.send(req,HttpResponse.BodyHandlers.ofString());
        return new Result(result.statusCode(),result.body());
    }
    Result transfer(Client from,Client to,String amount,UUID key) throws Exception {
        return request("POST","/api/v1/transfers",Map.of("destinationKey",to.key().toString(),
            "amount",amount,"description","Teste"),from.token(),key);
    }
    BigDecimal balance(Client client) {
        return ledger.balance(client.ledger());
    }
    List<Result> together(Callable<Result> first,Callable<Result> second) throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        var ready=new CountDownLatch(2);
        var go=new CountDownLatch(1);
        try {
            var a=pool.submit(() -> {ready.countDown();go.await();return first.call();});
            var b=pool.submit(() -> {ready.countDown();go.await();return second.call();});
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();
            go.countDown();
            return List.of(a.get(30,TimeUnit.SECONDS),b.get(30,TimeUnit.SECONDS));
        } finally {go.countDown();pool.shutdownNow();}
    }
    void assertStatus(Result result,int status) {
        assertThat(result.status()).as(result.body()).isEqualTo(status);
    }
    UUID operation(Result result) {
        return UUID.fromString(json.readTree(result.body()).path("id").asText());
    }
    int transfers(Client source) {
        return jdbc.queryForObject("select count(*) from ledger_operations where account_id=? and kind='TRANSFER'",
            Integer.class,source.account());
    }

    @AfterEach
    void reconcileAllCommittedOperations() {
        Integer invalid=jdbc.queryForObject("""
            select count(*) from (
                select o.id from ledger_operations o
                left join ledger_postings p on p.operation_id=o.id
                group by o.id,o.amount
                having count(p.id)<>2
                    or coalesce(sum(case when p.side='DEBIT' then p.amount else 0 end),0)<>o.amount
                    or coalesce(sum(case when p.side='CREDIT' then p.amount else 0 end),0)<>o.amount
            ) broken
            """,Integer.class);
        assertThat(invalid).isZero();
        Integer negative=jdbc.queryForObject("""
            select count(*) from (
                select a.id from customer_accounts a
                left join ledger_postings p on p.ledger_account_id=a.ledger_account_id
                group by a.id
                having coalesce(sum(case when p.side='CREDIT' then p.amount else -p.amount end),0)<0
            ) broken
            """,Integer.class);
        assertThat(negative).isZero();
    }

    @Test
    void keysTransferStatementsAndReceiptAuthorization() throws Exception {
        Client a=client("100"),b=client("0"),stranger=client("0");
        Result repeatedKey=request("POST","/api/v1/pix-keys",null,a.token(),null);
        assertThat(json.readTree(repeatedKey.body()).path("key").asText()).isEqualTo(a.key().toString());
        assertThat(json.readTree(request("GET","/api/v1/pix-keys/me",null,a.token(),null).body()).size()).isEqualTo(1);
        assertStatus(request("GET","/api/v1/pix-keys/"+b.key().toString().toUpperCase(),null,a.token(),null),200);
        Result sent=transfer(a,b,"40.00",UUID.randomUUID());
        assertStatus(sent,201);
        UUID id=operation(sent);
        assertThat(balance(a)).isEqualByComparingTo("60.00");
        assertThat(balance(b)).isEqualByComparingTo("40.00");
        assertStatus(request("GET","/api/v1/transfers/"+id,null,a.token(),null),200);
        assertStatus(request("GET","/api/v1/transfers/"+id,null,b.token(),null),200);
        assertStatus(request("GET","/api/v1/operations/"+id,null,b.token(),null),200);
        assertStatus(request("GET","/api/v1/transfers/"+id,null,stranger.token(),null),404);
        assertStatus(request("GET","/api/v1/operations/"+id,null,stranger.token(),null),404);
        String audit=token(user("AUDITOR"),"AUDITOR");
        assertStatus(request("GET","/api/v1/transfers/"+id,null,audit,null),200);
        assertStatus(request("GET","/api/v1/transfers/"+id,null,managerToken,null),200);
        assertStatus(request("POST","/api/v1/transfers",Map.of("destinationKey",b.key(),"amount","1"),audit,UUID.randomUUID()),403);
        assertStatus(request("POST","/api/v1/pix-keys",null,managerToken,null),403);
        assertStatus(request("POST","/api/v1/transfers",Map.of("destinationKey",b.key(),"amount","1"),null,UUID.randomUUID()),401);
        for(Client c:List.of(a,b)) {
            JsonNode entries=json.readTree(request("GET","/api/v1/accounts/me/statement",null,c.token(),null).body());
            BigDecimal reconstructed=BigDecimal.ZERO;
            for(JsonNode entry:entries) {
                BigDecimal amount=new BigDecimal(entry.path("amount").asText());
                reconstructed=reconstructed.add("CREDIT".equals(entry.path("side").asText())?amount:amount.negate());
            }
            assertThat(reconstructed).isEqualByComparingTo(balance(c));
        }
    }

    @Test
    void lostResponseReplayAndPayloadConflict() throws Exception {
        Client a=client("100"),b=client("0"),c=client("0");
        UUID key=UUID.randomUUID();
        // O cliente descarta a primeira resposta; a segunda chamada deve recuperar o commit.
        assertStatus(transfer(a,b,"10.00",key),201);
        Result replay=request("POST","/api/v1/transfers",Map.of("destinationKey",b.key().toString().toUpperCase(),
            "amount","10.0","description"," Teste "),a.token(),key);
        assertStatus(replay,201);
        assertThat(operation(replay)).isEqualTo(jdbc.queryForObject(
            "select operation_id from financial_idempotency where actor_id=? and kind='TRANSFER' and request_key=?",
            UUID.class,a.user(),key));
        assertStatus(transfer(a,b,"11.00",key),409);
        assertStatus(transfer(a,c,"10.00",key),409);
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a)).isEqualByComparingTo("90");
        assertThat(balance(b)).isEqualByComparingTo("10");
    }

    @RepeatedTest(3)
    void concurrentTransfersCannotOverspend() throws Exception {
        Client a=client("100"),b=client("0"),c=client("0");
        var results=together(() -> transfer(a,b,"80",UUID.randomUUID()),
                             () -> transfer(a,c,"80",UUID.randomUUID()));
        assertThat(results).extracting(Result::status).containsExactlyInAnyOrder(201,422);
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a)).isEqualByComparingTo("20");
        assertThat(balance(b).add(balance(c))).isEqualByComparingTo("80");
    }

    @RepeatedTest(3)
    void concurrentIdenticalKeyCreatesOneTransfer() throws Exception {
        Client a=client("100"),b=client("0");
        UUID key=UUID.randomUUID();
        var results=together(() -> transfer(a,b,"30",key),() -> transfer(a,b,"30",key));
        results.forEach(r -> assertStatus(r,201));
        assertThat(operation(results.getFirst())).isEqualTo(operation(results.getLast()));
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a)).isEqualByComparingTo("70");
        assertThat(balance(b)).isEqualByComparingTo("30");
    }

    @Test
    void concurrentKeyWithDifferentPayloadConflicts() throws Exception {
        Client a=client("100"),b=client("0");
        UUID key=UUID.randomUUID();
        var results=together(() -> transfer(a,b,"30",key),() -> transfer(a,b,"40",key));
        assertThat(results).extracting(Result::status).containsExactlyInAnyOrder(201,409);
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a).add(balance(b))).isEqualByComparingTo("100");
    }

    @RepeatedTest(3)
    void opposingTransfersUseTheSameLockOrder() throws Exception {
        Client a=client("100"),b=client("100");
        var results=together(() -> transfer(a,b,"25",UUID.randomUUID()),
                             () -> transfer(b,a,"25",UUID.randomUUID()));
        results.forEach(r -> assertStatus(r,201));
        assertThat(balance(a)).isEqualByComparingTo("100");
        assertThat(balance(b)).isEqualByComparingTo("100");
    }

    @Test
    void operationAndDailyLimitsAreCheckedUnderLock() throws Exception {
        Client a=client("5000"),b=client("0"),c=client("0");
        jdbc.update("update customer_accounts set transfer_limit_per_operation=100,transfer_limit_daily=100 where id=?",a.account());
        assertStatus(transfer(a,b,"101",UUID.randomUUID()),422);
        var results=together(() -> transfer(a,b,"80",UUID.randomUUID()),
                             () -> transfer(a,c,"80",UUID.randomUUID()));
        assertThat(results).extracting(Result::status).containsExactlyInAnyOrder(201,422);
        assertThat(balance(a)).isEqualByComparingTo("4920");
        assertThat(transfers(a)).isEqualTo(1);
    }

    @Test
    void rejectsInvalidInactiveAndSelfTransfersWithoutWrites() throws Exception {
        Client a=client("100"),b=client("0");
        assertStatus(transfer(a,a,"10",UUID.randomUUID()),422);
        for(String amount:List.of("0","-1","0.001","invalid","100000000000000000.00"))
            assertStatus(transfer(a,b,amount,UUID.randomUUID()),400);
        assertStatus(transfer(a,b,"1",null),400);
        assertStatus(request("POST","/api/v1/transfers",Map.of("destinationKey","bad","amount","1"),a.token(),UUID.randomUUID()),400);
        assertStatus(request("POST","/api/v1/transfers",Map.of("destinationKey",UUID.randomUUID(),"amount","1"),a.token(),UUID.randomUUID()),404);
        jdbc.update("update customer_accounts set status='BLOCKED' where id=?",b.account());
        assertStatus(transfer(a,b,"1",UUID.randomUUID()),404);
        jdbc.update("update customer_accounts set status='ACTIVE' where id=?",b.account());
        jdbc.update("update customer_accounts set status='BLOCKED' where id=?",a.account());
        assertStatus(transfer(a,b,"1",UUID.randomUUID()),404);
        assertThat(transfers(a)).isZero();
        assertThat(balance(a)).isEqualByComparingTo("100");
    }

    @Test
    void transferAndDepositReversalCannotSpendTheSameMoney() throws Exception {
        Client a=client("100"),b=client("0");
        UUID deposit=jdbc.queryForObject("select id from ledger_operations where kind='DEPOSIT' and account_id=?",
            UUID.class,a.account());
        var results=together(() -> transfer(a,b,"80",UUID.randomUUID()),
            () -> request("POST","/api/v1/admin/deposits/"+deposit+"/reversal",
                Map.of("reason","Disputa de saldo"),managerToken,UUID.randomUUID()));
        assertThat(results).extracting(Result::status).containsExactlyInAnyOrder(201,422);
        if(results.getFirst().status()==201) {
            assertThat(balance(a)).isEqualByComparingTo("20");
            assertThat(balance(b)).isEqualByComparingTo("80");
        } else {
            assertThat(balance(a)).isEqualByComparingTo("0");
            assertThat(balance(b)).isEqualByComparingTo("0");
        }
    }

    void installCreditFailure(Client destination,String sqlState,int failures) {
        jdbc.execute("create sequence phase3_retry_count start 1");
        jdbc.execute("""
            create function phase3_fail_credit() returns trigger language plpgsql as $$
            begin
                if NEW.ledger_account_id='%s'::uuid and NEW.side='CREDIT' then
                    if nextval('phase3_retry_count') <= %d then
                        raise exception 'injected credit failure' using errcode='%s';
                    end if;
                end if;
                return NEW;
            end $$
            """.formatted(destination.ledger(),failures,sqlState));
        jdbc.execute("create trigger phase3_credit_fault before insert on ledger_postings for each row execute function phase3_fail_credit()");
    }
    void removeCreditFailure() {
        jdbc.execute("drop trigger if exists phase3_credit_fault on ledger_postings");
        jdbc.execute("drop function if exists phase3_fail_credit()");
        jdbc.execute("drop sequence if exists phase3_retry_count");
    }

    @Test
    void failureAfterDebitRollsBackEverythingAndSameKeyCanRetry() throws Exception {
        Client a=client("100"),b=client("0");
        UUID key=UUID.randomUUID();
        installCreditFailure(b,"23514",100);
        try {
            assertStatus(transfer(a,b,"20",key),500);
            assertThat(transfers(a)).isZero();
            assertThat(balance(a)).isEqualByComparingTo("100");
            assertThat(balance(b)).isEqualByComparingTo("0");
            assertThat(jdbc.queryForObject("select count(*) from financial_idempotency where actor_id=? and request_key=?",
                Integer.class,a.user(),key)).isZero();
        } finally {removeCreditFailure();}
        assertStatus(transfer(a,b,"20",key),201);
        assertThat(transfers(a)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings={"40001","40P01","55P03"})
    void retriesRecoverableDatabaseErrorsWithANewTransaction(String state) throws Exception {
        Client a=client("100"),b=client("0");
        installCreditFailure(b,state,1);
        try {
            assertStatus(transfer(a,b,"20",UUID.randomUUID()),201);
            assertThat(jdbc.queryForObject("select last_value from phase3_retry_count",Long.class)).isEqualTo(2L);
            assertThat(transfers(a)).isEqualTo(1);
            assertThat(balance(a)).isEqualByComparingTo("80");
            assertThat(balance(b)).isEqualByComparingTo("20");
        } finally {removeCreditFailure();}
    }

    @Test
    void stopsAfterThreeRecoverableFailuresWithoutPartialWrites() throws Exception {
        Client a=client("100"),b=client("0");
        UUID key=UUID.randomUUID();
        installCreditFailure(b,"40001",100);
        try {
            assertStatus(transfer(a,b,"20",key),503);
            assertThat(jdbc.queryForObject("select last_value from phase3_retry_count",Long.class)).isEqualTo(3L);
            assertThat(transfers(a)).isZero();
            assertThat(balance(a)).isEqualByComparingTo("100");
            assertThat(balance(b)).isEqualByComparingTo("0");
        } finally {removeCreditFailure();}
        assertStatus(transfer(a,b,"20",key),201);
    }
}
