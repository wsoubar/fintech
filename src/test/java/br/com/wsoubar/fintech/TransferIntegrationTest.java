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
    static final org.testcontainers.kafka.KafkaContainer kafka =
        new org.testcontainers.kafka.KafkaContainer("apache/kafka:4.1.1");
    static final org.testcontainers.containers.GenericContainer<?> redis =
        new org.testcontainers.containers.GenericContainer<>("redis:7.4-alpine");
    static { redis.withExposedPorts(6379); postgres.start(); kafka.start(); redis.start(); }
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host",redis::getHost);
        registry.add("spring.data.redis.port",()->redis.getMappedPort(6379));
        registry.add("app.kafka.bootstrap",kafka::getBootstrapServers);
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
        UUID key=UUID.fromString(json.readTree(created.body()).path("key").asString());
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
        return UUID.fromString(json.readTree(result.body()).path("id").asString());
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
        assertThat(json.readTree(repeatedKey.body()).path("key").asString()).isEqualTo(a.key().toString());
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
                BigDecimal amount=new BigDecimal(entry.path("amount").asString());
                reconstructed=reconstructed.add("CREDIT".equals(entry.path("side").asString())?amount:amount.negate());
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

    @Autowired br.com.wsoubar.fintech.scheduling.ScheduleService schedules;
    @Autowired br.com.wsoubar.fintech.events.EventDelivery events;

    UUID schedule(Client a, Client b, String amount) {
        var v=schedules.create(a.user(),new br.com.wsoubar.fintech.transfers.PixKey(b.key()),
            Money.parse(amount),"Agendado",Instant.now().plusSeconds(3600));
        jdbc.update("update transfer_schedules set due_at=clock_timestamp()-interval '1 second' where id=?",v.id());
        return v.id();
    }
    @RepeatedTest(3)
    void workersAndRestartExecuteOccurrenceOnlyOnce() throws Exception {
        Client a=client("100"),b=client("0");
        UUID id=schedule(a,b,"30");
        together(() -> new Result(schedules.runOne()?200:204,""),
                 () -> new Result(schedules.runOne()?200:204,""));
        assertThat(schedules.get(a.user(),id).status()).isEqualTo("COMPLETED");
        assertThat(schedules.runOne()).isFalse();
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a)).isEqualByComparingTo("70");
        assertThat(jdbc.queryForObject("select count(*) from event_outbox where operation_id=?",
            Integer.class,schedules.get(a.user(),id).operationId())).isEqualTo(1);
    }
    @RepeatedTest(3)
    void cancellationAndExecutionHaveOneWinner() throws Exception {
        Client a=client("100"),b=client("0");
        UUID id=schedule(a,b,"30");
        together(() -> {schedules.runOne();return new Result(200,"");},
            () -> {
                try {schedules.cancel(a.user(),id);return new Result(200,"");}
                catch(org.springframework.web.server.ResponseStatusException ex) {
                    return new Result(ex.getStatusCode().value(),"");
                }
            });
        String state=schedules.get(a.user(),id).status();
        assertThat(state).isIn("CANCELLED","COMPLETED");
        assertThat(transfers(a)).isEqualTo(state.equals("CANCELLED")?0:1);
    }
    @Test
    void insufficientFundsFailsWithoutOutboxAndTechnicalFailureRollsBack() throws Exception {
        Client a=client("10"),b=client("0");
        UUID id=schedule(a,b,"30");
        schedules.runOne();
        assertThat(schedules.get(a.user(),id).status()).isEqualTo("FAILED");
        assertThat(transfers(a)).isZero();
        UUID second=schedule(a,b,"5");
        installCreditFailure(b,"23514",1);
        try {org.assertj.core.api.Assertions.assertThatThrownBy(schedules::runOne).isInstanceOf(RuntimeException.class);}
        finally {removeCreditFailure();}
        assertThat(schedules.get(a.user(),second).status()).isEqualTo("PENDING");
        assertThat(transfers(a)).isZero();
        schedules.runOne();
        assertThat(schedules.get(a.user(),second).status()).isEqualTo("COMPLETED");
    }
    @Test
    void scheduleHttpOwnershipFutureOffsetAndCancellation() throws Exception {
        Client a=client("100"),b=client("0");
        String due="2027-01-15T10:00:00-03:00";
        Result created=request("POST","/api/v1/schedules",Map.of("destinationKey",b.key(),"amount","10",
            "dueAt",due),a.token(),null);
        assertStatus(created,201);
        UUID id=operation(created);
        assertThat(schedules.get(a.user(),id).dueAt()).isEqualTo(java.time.OffsetDateTime.parse(due).toInstant());
        assertStatus(request("GET","/api/v1/schedules/"+id,null,b.token(),null),404);
        assertStatus(request("POST","/api/v1/schedules/"+id+"/cancel",null,b.token(),null),404);
        assertStatus(request("POST","/api/v1/schedules/"+id+"/cancel",null,a.token(),null),200);
        assertStatus(request("POST","/api/v1/schedules/"+id+"/cancel",null,a.token(),null),200);
        assertStatus(request("GET","/api/v1/schedules",null,managerToken,null),403);
        assertStatus(request("POST","/api/v1/schedules",Map.of("destinationKey",b.key(),"amount","10",
            "dueAt","2020-01-01T00:00:00Z"),a.token(),null),400);
        assertThat(java.time.OffsetDateTime.parse("2018-11-04T01:30:00-02:00").toInstant())
            .isEqualTo(Instant.parse("2018-11-04T03:30:00Z"));
    }
    @Test
    void brokerOutageRetryAndDuplicatePublicationDoNotDuplicateEffects() throws Exception {
        Client a=client("100"),b=client("0");
        UUID id=schedule(a,b,"20");
        schedules.runOne();
        UUID operation=schedules.get(a.user(),id).operationId();
        UUID event=jdbc.queryForObject("select id from event_outbox where operation_id=?",UUID.class,operation);
        // Um produtor apontando para broker indisponível preserva a outbox.
        try(var unavailable=new br.com.wsoubar.fintech.events.EventDelivery(jdbc,
            new org.springframework.jdbc.support.JdbcTransactionManager(jdbc.getDataSource()),"localhost:1")) {
            unavailable.publishOne();
        }
        assertThat(jdbc.queryForObject("select count(*) from event_outbox where published_at is null",Integer.class)).isPositive();
        jdbc.update("update event_outbox set next_attempt_at=clock_timestamp() where published_at is null");
        for(int i=0;i<200 && jdbc.queryForObject("select count(*) from event_outbox where published_at is null",Integer.class)>0;i++)
            events.publishOne();
        assertThat(jdbc.queryForObject("select published_at is not null from event_outbox where id=?",Boolean.class,event)).isTrue();
        // Simula queda após ACK do Kafka e antes do commit do marcador de publicação.
        jdbc.update("update event_outbox set published_at=null where id=?",event);
        events.publishOne();
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        while(System.nanoTime()<deadline &&
            jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)==0)
            events.consume();
        for(int i=0;i<10;i++) events.consume();
        assertThat(jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)).isEqualTo(1);
        assertThat(transfers(a)).isEqualTo(1);
        assertThat(balance(a)).isEqualByComparingTo("80");
    }

    @Test
    void malformedEventsAreQuarantinedAndValidDuplicatesAreConsumedOnce() throws Exception {
        Client a=client("100"),b=client("0");
        UUID id=schedule(a,b,"10");
        schedules.runOne();
        String payload=jdbc.queryForObject("select payload from event_outbox where operation_id=?",
            String.class,schedules.get(a.user(),id).operationId());
        var config=new java.util.Properties();
        config.put("bootstrap.servers",kafka.getBootstrapServers());
        config.put("key.serializer","org.apache.kafka.common.serialization.StringSerializer");
        config.put("value.serializer","org.apache.kafka.common.serialization.StringSerializer");
        try(var producer=new org.apache.kafka.clients.producer.KafkaProducer<String,String>(config)) {
            String topic=br.com.wsoubar.fintech.events.EventDelivery.TOPIC;
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic,"invalid","{")).get();
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic,"valid",payload)).get();
            producer.send(new org.apache.kafka.clients.producer.ProducerRecord<>(topic,"valid",payload)).get();
        }
        UUID event=UUID.fromString(json.readTree(payload).path("eventId").asString());
        long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
        while(System.nanoTime()<deadline &&
            (jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)==0 ||
             jdbc.queryForObject("select count(*) from event_failures",Integer.class)==0))
            events.consume();
        assertThat(jdbc.queryForObject("select count(*) from event_failures",Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)).isEqualTo(1);
    }

    @Test
    void consumerDatabaseFailureRollsBackAndRedeliversWithoutRestart() throws Exception {
        Client a=client("100"),b=client("0");
        UUID id=schedule(a,b,"10");
        schedules.runOne();
        UUID event=jdbc.queryForObject("select id from event_outbox where operation_id=?",
            UUID.class,schedules.get(a.user(),id).operationId());
        while(jdbc.queryForObject("select published_at is null from event_outbox where id=?",Boolean.class,event))
            events.publishOne();
        jdbc.execute("create sequence phase5_consumer_attempt");
        jdbc.execute("""
            create function phase5_consumer_failure() returns trigger language plpgsql as $$
            begin
              if NEW.event_id='%s'::uuid and nextval('phase5_consumer_attempt')=1 then
                raise exception 'injected inbox failure';
              end if;
              return NEW;
            end $$
            """.formatted(event));
        jdbc.execute("create trigger phase5_inbox_fault before insert on consumed_events for each row execute function phase5_consumer_failure()");
        try {
            boolean failed=false;
            long deadline=System.nanoTime()+Duration.ofSeconds(30).toNanos();
            while(System.nanoTime()<deadline &&
                jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)==0) {
                try {events.consume();}
                catch(org.springframework.dao.DataAccessException ex) {failed=true;}
            }
            assertThat(failed).isTrue();
            assertThat(jdbc.queryForObject("select count(*) from consumed_events where event_id=?",Integer.class,event)).isEqualTo(1);
        } finally {
            jdbc.execute("drop trigger phase5_inbox_fault on consumed_events");
            jdbc.execute("drop function phase5_consumer_failure()");
            jdbc.execute("drop sequence phase5_consumer_attempt");
        }
    }
    void allowReview() {
        jdbc.update("insert into fraud_reviewers(user_id) values (?) on conflict do nothing",manager);
    }
    void highLimits(Client a) {
        jdbc.update("update customer_accounts set transfer_limit_per_operation=10000,transfer_limit_daily=20000 where id=?",a.account());
    }
    UUID pending(Client a,Client b,UUID key) throws Exception {
        highLimits(a);
        Result result=transfer(a,b,"2000",key);
        assertStatus(result,201);
        assertThat(json.readTree(result.body()).path("status").asString()).isEqualTo("AWAITING_REVIEW");
        return UUID.fromString(json.readTree(result.body()).path("id").asString());
    }
    Result decision(UUID id,boolean approve,String access) throws Exception {
        return request("POST","/api/v1/admin/fraud-cases/"+id+"/decision",
            Map.of("approve",approve,"reason",approve ? "Origem confirmada" : "Risco confirmado"),access,null);
    }
    @RepeatedTest(3)
    void concurrentFraudApprovalsSettleOnlyOnce() throws Exception {
        allowReview();
        Client a=client("3000"),b=client("0");
        UUID key=UUID.randomUUID(),id=pending(a,b,key);
        assertThat(balance(a)).isEqualByComparingTo("3000");
        assertThat(ledger.available(a.ledger())).isEqualByComparingTo("1000");
        var replay=transfer(a,b,"2000",key);
        assertThat(json.readTree(replay.body()).path("id").asString()).isEqualTo(id.toString());
        assertStatus(transfer(a,b,"2001",key),409);
        var results=together(()->decision(id,true,managerToken),()->decision(id,true,managerToken));
        for(var r:results) assertStatus(r,200);
        String op=json.readTree(results.getFirst().body()).path("id").asString();
        assertThat(json.readTree(results.getLast().body()).path("id").asString()).isEqualTo(op);
        assertThat(balance(a)).isEqualByComparingTo("1000");
        assertThat(balance(b)).isEqualByComparingTo("2000");
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from event_outbox where operation_id=?",Integer.class,UUID.fromString(op))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select decided_by from fraud_cases where id=?",UUID.class,id)).isEqualTo(manager);
        assertThat(jdbc.queryForObject("select decision_reason from fraud_cases where id=?",String.class,id)).isEqualTo("Origem confirmada");
        assertThat(json.readTree(transfer(a,b,"2000",key).body()).path("id").asString()).isEqualTo(op);
    }
    @Test
    void reservedFundsCannotBeSpentOrReversedAndRejectionReleases() throws Exception {
        allowReview();
        Client a=client("3000"),b=client("0");
        UUID id=pending(a,b,UUID.randomUUID());
        Result view=request("GET","/api/v1/accounts/me/balance",null,a.token(),null);
        assertThat(json.readTree(view.body()).path("reserved").asString()).isEqualTo("2000.00");
        assertThat(json.readTree(view.body()).path("available").asString()).isEqualTo("1000.00");
        assertStatus(transfer(a,b,"1001",UUID.randomUUID()),422);
        UUID deposit=jdbc.queryForObject("select id from ledger_operations where account_id=? and kind='DEPOSIT'",UUID.class,a.account());
        assertStatus(request("POST","/api/v1/admin/deposits/"+deposit+"/reversal",Map.of("reason","Teste"),managerToken,UUID.randomUUID()),422);
        assertStatus(decision(id,false,managerToken),200);
        assertThat(ledger.available(a.ledger())).isEqualByComparingTo("3000");
        assertStatus(decision(id,true,managerToken),200);
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select status from fraud_cases where id=?",String.class,id)).isEqualTo("REJECTED");
    }
    @RepeatedTest(3)
    void expirationVersusApprovalCannotSettleExpiredReservation() throws Exception {
        allowReview();
        Client a=client("3000"),b=client("0");
        UUID id=pending(a,b,UUID.randomUUID());
        jdbc.update("update fraud_cases set expires_at=clock_timestamp()-interval '1 second' where id=?",id);
        var results=together(()->decision(id,true,managerToken),()->{
            schedulesForFraudExpiration(); return new Result(200,"");
        });
        for(var result:results) assertStatus(result,200);
        assertThat(jdbc.queryForObject("select status from fraud_cases where id=?",String.class,id)).isEqualTo("EXPIRED");
        assertThat(ledger.available(a.ledger())).isEqualByComparingTo("3000");
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select decision_reason from fraud_cases where id=?",String.class,id)).isEqualTo("Prazo de análise expirado");
    }
    @Autowired br.com.wsoubar.fintech.transfers.TransferService fraudTransfers;
    void schedulesForFraudExpiration() { fraudTransfers.expireFraud(); }
    @Test
    void fraudReviewRequiresSpecificActiveManagerAndReason() throws Exception {
        Client a=client("3000"),b=client("0"),stranger=client("0");
        UUID id=pending(a,b,UUID.randomUUID());
        assertStatus(decision(id,true,managerToken),403);
        assertStatus(request("GET","/api/v1/admin/fraud-cases",null,managerToken,null),403);
        assertStatus(decision(id,true,a.token()),403);
        assertStatus(decision(id,true,token(user("AUDITOR"),"AUDITOR")),403);
        assertStatus(request("GET","/api/v1/transfers/"+id,null,stranger.token(),null),404);
        allowReview();
        var cases=request("GET","/api/v1/admin/fraud-cases",null,managerToken,null);
        assertStatus(cases,200);
        var listed=json.readTree(cases.body()).get(0);
        assertThat(listed.path("amount").isString()).isTrue();
        assertThat(new BigDecimal(listed.path("amount").asString())).isPositive();
        assertThat(listed.path("rules").isString()).isTrue();
        assertStatus(request("POST","/api/v1/admin/fraud-cases/"+id+"/decision",Map.of("approve",true,"reason"," "),managerToken,null),400);
        jdbc.update("update app_users set status='BLOCKED' where id=?",manager);
        assertStatus(decision(id,true,managerToken),403);
    }
    @Test
    void redisUnavailableFailsClosedButCommittedReplayStillWorks() throws Exception {
        Client a=client("100"),b=client("0");
        UUID done=UUID.randomUUID(),fresh=UUID.randomUUID();
        assertStatus(transfer(a,b,"10",done),201);
        var docker=redis.getDockerClient();
        docker.pauseContainerCmd(redis.getContainerId()).exec();
        try {
            assertStatus(transfer(a,b,"10",fresh),503);
            assertStatus(transfer(a,b,"10",done),201);
            assertThat(balance(b)).isEqualByComparingTo("10");
        } finally { docker.unpauseContainerCmd(redis.getContainerId()).exec(); }
        assertStatus(transfer(a,b,"10",fresh),201);
        assertThat(balance(b)).isEqualByComparingTo("20");
    }
    @Test
    void redisCountsFailedAttemptsAndEnforcesReviewAndHardLimit() throws Exception {
        Client a=client("100"),b=client("0");
        for(int i=0;i<5;i++) assertStatus(transfer(a,b,"101",UUID.randomUUID()),422);
        UUID key=UUID.randomUUID();
        Result result=transfer(a,b,"1",key);
        UUID id=UUID.fromString(json.readTree(result.body()).path("id").asString());
        assertThat(json.readTree(result.body()).path("status").asString()).isEqualTo("AWAITING_REVIEW");
        assertThat(jdbc.queryForObject("select rules from fraud_cases where id=?",String.class,id)).contains("ATTEMPT_VOLUME");
        for(int i=0;i<14;i++) assertStatus(transfer(a,b,"101",UUID.randomUUID()),422);
        assertStatus(transfer(a,b,"1",UUID.randomUUID()),429);
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("1");
        assertStatus(transfer(a,b,"1",key),201);
        assertThat(redis.execInContainer("redis-cli","TTL","fraud:attempts:"+a.user()).getStdout().strip()).isNotEqualTo("-1");
    }
    @Test
    void scheduleAwaitsReviewAndDecisionCompletesIt() throws Exception {
        allowReview();
        Client a=client("3000"),b=client("0"); highLimits(a);
        UUID schedule=schedule(a,b,"2000");
        assertThat(schedules.runOne()).isTrue();
        assertThat(jdbc.queryForObject("select status from transfer_schedules where id=?",String.class,schedule)).isEqualTo("REVIEW");
        UUID caseId=jdbc.queryForObject("select fraud_case_id from transfer_schedules where id=?",UUID.class,schedule);
        assertStatus(decision(caseId,true,managerToken),200);
        assertThat(jdbc.queryForObject("select status from transfer_schedules where id=?",String.class,schedule)).isEqualTo("COMPLETED");
        assertThat(balance(b)).isEqualByComparingTo("2000");
    }

    @RepeatedTest(3)
    void concurrentReservationAndSpendingCannotExceedAvailableBalance() throws Exception {
        Client a=client("3000"),b=client("0"),c=client("0"); highLimits(a);
        var results=together(()->transfer(a,b,"2000",UUID.randomUUID()),()->transfer(a,c,"1500",UUID.randomUUID()));
        assertThat(results.stream().map(Result::status).sorted().toList()).containsExactly(201,422);
        assertThat(ledger.available(a.ledger())).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        assertThat(balance(a).subtract(ledger.reserved(a.ledger()))).isGreaterThanOrEqualTo(BigDecimal.ZERO);
    }
    @RepeatedTest(3)
    void concurrentFraudApprovalAndRejectionHaveOneWinner() throws Exception {
        allowReview(); Client a=client("3000"),b=client("0"); UUID id=pending(a,b,UUID.randomUUID());
        var results=together(()->decision(id,true,managerToken),()->decision(id,false,managerToken));
        for(var r:results) assertStatus(r,200);
        String state=jdbc.queryForObject("select status from fraud_cases where id=?",String.class,id);
        assertThat(state).isIn("APPROVED","REJECTED");
        assertThat(balance(b)).isEqualByComparingTo(state.equals("APPROVED") ? "2000" : "0");
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("0");
    }
    @Test
    void failedApprovalRollsBackLedgerOutboxAndDecisionThenRetries() throws Exception {
        allowReview(); Client a=client("3000"),b=client("0"); UUID id=pending(a,b,UUID.randomUUID());
        jdbc.execute("""
            create function phase6_fault() returns trigger language plpgsql as $$
            begin raise exception 'injected outbox failure'; end $$
            """);
        jdbc.execute("create trigger phase6_fault before insert on event_outbox for each row execute function phase6_fault()");
        try { assertStatus(decision(id,true,managerToken),500); }
        finally {
            jdbc.execute("drop trigger phase6_fault on event_outbox");
            jdbc.execute("drop function phase6_fault()");
        }
        assertThat(jdbc.queryForObject("select status from fraud_cases where id=?",String.class,id)).isEqualTo("PENDING");
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("2000");
        assertThat(jdbc.queryForObject("select count(*) from ledger_operations where account_id=? and kind='TRANSFER'",Integer.class,a.account())).isZero();
        assertStatus(decision(id,true,managerToken),200);
        assertThat(balance(b)).isEqualByComparingTo("2000");
    }

    @RepeatedTest(3)
    void sameSuspiciousRequestReservesOnlyOnceUnderConcurrency() throws Exception {
        Client a=client("3000"),b=client("0"); highLimits(a); UUID key=UUID.randomUUID();
        var results=together(()->transfer(a,b,"2000",key),()->transfer(a,b,"2000",key));
        for(var r:results) assertStatus(r,201);
        assertThat(json.readTree(results.getFirst().body()).path("id").asString())
            .isEqualTo(json.readTree(results.getLast().body()).path("id").asString());
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("2000");
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select count(*) from fraud_cases where actor_id=? and request_key=?",Integer.class,a.user(),key)).isEqualTo(1);
    }

    @Test
    void scheduleReplayingRejectedCaseDoesNotTryToPostIt() throws Exception {
        allowReview(); Client a=client("3000"),b=client("0"); highLimits(a);
        UUID id=schedule(a,b,"2000");
        var receipt=fraudTransfers.transfer(a.user(),new br.com.wsoubar.fintech.transfers.PixKey(b.key()),Money.parse("2000"),"Agendado",id);
        assertThat(receipt.status()).isEqualTo("AWAITING_REVIEW");
        assertStatus(decision(receipt.id(),false,managerToken),200);
        assertThat(schedules.runOne()).isTrue();
        assertThat(schedules.get(a.user(),id).status()).isEqualTo("FAILED");
        assertThat(schedules.get(a.user(),id).failure()).isEqualTo("REJECTED");
        assertThat(ledger.reserved(a.ledger())).isEqualByComparingTo("0");
        assertThat(balance(b)).isEqualByComparingTo("0");
    }

    @Autowired br.com.wsoubar.fintech.operations.OperationalMonitor monitor;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Value("${local.management.port}") int managementPort;

    @Test
    void auditCorrelationPermissionsAndRollback() throws Exception {
        Client a=client("20"),b=client("0");
        UUID correlation=UUID.randomUUID(),key=UUID.randomUUID();
        var req=HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/v1/transfers"))
            .timeout(Duration.ofSeconds(20)).header("Authorization","Bearer "+a.token())
            .header("Content-Type","application/json").header("Idempotency-Key",key.toString())
            .header("X-Correlation-ID",correlation.toString())
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                "destinationKey",b.key(),"amount","1.00","description","não copiar segredo para auditoria")))).build();
        var response=http.send(req,HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains(correlation.toString());
        UUID op=UUID.fromString(json.readTree(response.body()).path("id").asString());
        assertThat(jdbc.queryForObject("select actor_id from audit_events where resource_id=? and action='TRANSFER'",UUID.class,op)).isEqualTo(a.user());
        assertThat(jdbc.queryForObject("select correlation_id from audit_events where resource_id=? and action='TRANSFER'",UUID.class,op)).isEqualTo(correlation);
        String auditor=token(user("AUDITOR"),"AUDITOR");
        var list=request("GET","/api/v1/admin/audit-events?correlation="+correlation,null,auditor,null);
        assertStatus(list,200);
        assertThat(list.body()).contains(correlation.toString(),"TRANSFER").doesNotContain("não copiar", "password", "Bearer");
        assertStatus(request("GET","/api/v1/admin/audit-events",null,a.token(),null),403);
        assertStatus(request("GET","/api/v1/admin/audit-events",null,managerToken,null),403);
        assertStatus(request("POST","/api/v1/admin/audit-events",Map.of(),auditor,null),403);
        long before=jdbc.queryForObject("select count(*) from audit_events where resource='ledger_operations'",Long.class);
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            ledger.deposit(manager,a.account(),Money.parse("2"),"Rollback",UUID.randomUUID());
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("select count(*) from audit_events where resource='ledger_operations'",Long.class)).isEqualTo(before);
    }

    @Test
    void applicationCredentialCannotMutateOrTruncateLedgerAndAudit() throws Exception {
        Client a=client("10");
        String role="runtime_"+UUID.randomUUID().toString().replace("-","");
        String password=UUID.randomUUID().toString();
        jdbc.execute("create role "+role+" login password '"+password+"'");
        jdbc.execute("grant fintech_runtime to "+role);
        try(var connection=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),role,password);
            var statement=connection.createStatement()) {
            assertThat(statement.executeQuery("select count(*) from ledger_postings").next()).isTrue();
            for(String table:List.of("ledger_operations","ledger_postings","audit_events")) {
                for(String sql:List.of("update "+table+" set id=id where false","delete from "+table+" where false",
                    "truncate "+table+" cascade","alter table "+table+" disable trigger all")) {
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->statement.execute(sql))
                        .isInstanceOf(java.sql.SQLException.class)
                        .satisfies(ex->assertThat(((java.sql.SQLException)ex).getSQLState()).isEqualTo("42501"));
                }
            }
            statement.executeUpdate("insert into audit_events(action,resource,result,correlation_id,origin) values ('TEST','test','OK',gen_random_uuid(),'HTTP')");
        }
        org.assertj.core.api.Assertions.assertThatThrownBy(()->jdbc.update("update audit_events set result='FORGED' where resource_id=?",a.account()))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void reconciliationDetectsCorruptionAndExportsOperationalMetrics() throws Exception {
        Client a=client("20"),b=client("0");
        UUID key=UUID.randomUUID();
        assertStatus(transfer(a,b,"1",key),201);
        assertStatus(transfer(a,b,"1",key),201);
        assertStatus(transfer(a,b,"1000",UUID.randomUUID()),422);
        assertThat(monitor.refresh().get("reconciliation.issues")).isZero();
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            // Somente a credencial administrativa de teste pode injetar corrupção.
            jdbc.execute("alter table ledger_postings disable trigger user");
            jdbc.update("update ledger_postings set amount=amount+1 where ledger_account_id=? and side='CREDIT'",b.ledger());
            assertThat(monitor.refresh().get("reconciliation.issues")).isPositive();
            status.setRollbackOnly();
        });
        assertThat(monitor.refresh().get("reconciliation.issues")).isZero();
        assertThat(metrics.find("fintech.idempotency.replays").tag("kind","TRANSFER").counter().count()).isPositive();
        assertThat(metrics.find("fintech.transfers").tag("result","FAILED").timer().count()).isPositive();
        assertStatus(request("GET","/actuator/prometheus",null,null,null),401);
        var exported=http.send(HttpRequest.newBuilder(URI.create("http://localhost:"+managementPort+"/actuator/prometheus")).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(exported.statusCode()).isEqualTo(200);
        assertThat(exported.body()).contains("fintech_reconciliation_issues 0.0", "fintech_outbox_oldest_seconds", "fintech_database_deadlocks", "fintech_idempotency_replays_total");
        assertThat(exported.body()).doesNotContain(a.user().toString(),a.token());
    }

    @Test
    void fraudAndLimitDecisionsHaveManagerAndCorrelationInAudit() throws Exception {
        allowReview();
        Client a=client("3000"),b=client("0");
        UUID id=pending(a,b,UUID.randomUUID());
        assertStatus(decision(id,false,managerToken),200);
        assertThat(jdbc.queryForObject("select actor_id from audit_events where action='FRAUD' and resource_id=? and result='REJECTED'",UUID.class,id)).isEqualTo(manager);
        var created=request("POST","/api/v1/accounts/me/limit-requests",Map.of("perOperation","11000","daily","22000"),a.token(),null);
        assertStatus(created,201);
        UUID limit=operation(created);
        assertStatus(request("POST","/api/v1/admin/limit-requests/"+limit+"/decision",Map.of("approve",true,"reason","Teste de auditoria"),managerToken,null),200);
        UUID correlation=jdbc.queryForObject("select correlation_id from audit_events where action='LIMIT_REQUEST' and resource_id=? and result='APPROVED'",UUID.class,limit);
        assertThat(jdbc.queryForObject("select actor_id from audit_events where action='LIMIT_REQUEST' and resource_id=? and result='APPROVED'",UUID.class,limit)).isEqualTo(manager);
        assertThat(jdbc.queryForObject("select count(*) from audit_events where action='ACCOUNT_LIMITS' and resource_id=? and correlation_id=?",Integer.class,a.account(),correlation)).isEqualTo(1);
    }

    @RepeatedTest(2)
    void realLockWaitAndDeadlockAreObservable() throws Exception {
        Client a=client("0"),b=client("0");
        double before=monitor.refresh().get("database.deadlocks");
        var pool=Executors.newFixedThreadPool(2);
        try(var first=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
            var second=java.sql.DriverManager.getConnection(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword())) {
            first.setAutoCommit(false); second.setAutoCommit(false);
            try(var s1=first.createStatement(); var s2=second.createStatement()) {
                s1.execute("set deadlock_timeout='100ms'"); s2.execute("set deadlock_timeout='100ms'");
                s1.executeQuery("select id from customer_accounts where id='"+a.account()+"' for update").close();
                s2.executeQuery("select id from customer_accounts where id='"+b.account()+"' for update").close();
                var blocked=pool.submit(()-> { try { s1.executeQuery("select id from customer_accounts where id='"+b.account()+"' for update").close(); first.commit(); return "OK"; }
                    catch(java.sql.SQLException ex) { first.rollback(); return ex.getSQLState(); } });
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(monitor.refresh().get("database.lock.waiters")==0 && System.nanoTime()<deadline) Thread.onSpinWait();
                assertThat(monitor.refresh().get("database.lock.waiters")).isPositive();
                var competing=pool.submit(()-> { try { s2.executeQuery("select id from customer_accounts where id='"+a.account()+"' for update").close(); second.commit(); return "OK"; }
                    catch(java.sql.SQLException ex) { second.rollback(); return ex.getSQLState(); } });
                assertThat(List.of(blocked.get(5,TimeUnit.SECONDS),competing.get(5,TimeUnit.SECONDS))).containsExactlyInAnyOrder("OK","40P01");
            }
        } finally { pool.shutdownNow(); }
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(monitor.refresh().get("database.deadlocks")<=before && System.nanoTime()<deadline) Thread.onSpinWait();
        assertThat(monitor.refresh().get("database.deadlocks")).isGreaterThan(before);
    }

    @Test
    void auditWriteFailureRollsBackFinancialEffectsAndCanRetry() throws Exception {
        Client a=client("10"),b=client("0");
        UUID key=UUID.randomUUID();
        jdbc.execute("create function phase7_audit_fault() returns trigger language plpgsql as $$ begin raise exception 'injected audit failure'; end $$");
        jdbc.execute("create trigger phase7_audit_fault before insert on audit_events for each row when (NEW.resource='ledger_operations') execute function phase7_audit_fault()");
        try {
            assertStatus(transfer(a,b,"1",key),500);
            assertThat(balance(a)).isEqualByComparingTo("10");
            assertThat(balance(b)).isZero();
            assertThat(transfers(a)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from financial_idempotency where actor_id=? and request_key=?",Integer.class,a.user(),key)).isZero();
        } finally {
            jdbc.execute("drop trigger phase7_audit_fault on audit_events");
            jdbc.execute("drop function phase7_audit_fault()");
        }
        assertStatus(transfer(a,b,"1",key),201);
        assertThat(transfers(a)).isEqualTo(1);
    }

    @Test
    void unresolvedKafkaAddressDoesNotPreventServiceConstruction() {
        try(var offline=new br.com.wsoubar.fintech.events.EventDelivery(jdbc,transactions,"fintech-broker-not-present.invalid:9092")) {
            // A construção não resolve DNS nem impede o contexto HTTP de iniciar.
            org.assertj.core.api.Assertions.assertThatThrownBy(offline::consume)
                .isInstanceOf(org.apache.kafka.common.KafkaException.class);
        }
    }

}
