package br.com.wsoubar.fintech;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
class FoundationIntegrationTest {
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    static {
        postgres.start();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired org.flywaydb.core.Flyway flyway;

    @Test
    void flywayCreatesConstrainedFoundation() {
        Integer migrations = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where success = true", Integer.class);
        assertThat(migrations).isPositive();
        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' and table_name in ('app_users','customer_accounts','ledger_accounts','refresh_tokens')",
                Integer.class);
        assertThat(tables).isEqualTo(4);
    }
    @Test
    void phaseSixDatabaseUpgradesWithoutLosingHistory() {
        jdbc.execute("create database phase7_upgrade");
        String url=postgres.getJdbcUrl().replace("/"+postgres.getDatabaseName(),"/phase7_upgrade");
        var config=org.flywaydb.core.Flyway.configure().dataSource(url,postgres.getUsername(),postgres.getPassword());
        config.target("9").load().migrate();
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource(url,postgres.getUsername(),postgres.getPassword());
        var old=new JdbcTemplate(source);
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
        java.util.UUID client=java.util.UUID.randomUUID(),manager=java.util.UUID.randomUUID(),account=java.util.UUID.randomUUID(),book=java.util.UUID.randomUUID(),op=java.util.UUID.randomUUID(),request=java.util.UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            old.update("insert into app_users(id,login,password_hash,role,status) values (?,?,'fixture','CLIENTE','ACTIVE'),(?,?,'fixture','GERENTE','ACTIVE')",client,client+"@example.test",manager,manager+"@example.test");
            old.update("insert into ledger_accounts(id,kind) values (?,'CUSTOMER_LIABILITY')",book);
            old.update("insert into customer_accounts(id,owner_id,ledger_account_id,status) values (?,?,?,'ACTIVE')",account,client,book);
            old.update("insert into ledger_operations(id,kind,account_id,actor_id,amount,reason,created_at) values (?,'DEPOSIT',?,?,50,'Histórico',clock_timestamp()-interval '1 day')",op,account,manager);
            old.update("insert into ledger_postings(id,operation_id,ledger_account_id,side,amount) values (gen_random_uuid(),?,'00000000-0000-0000-0000-000000000001','DEBIT',50),(gen_random_uuid(),?,?,'CREDIT',50)",op,op,book);
            old.update("insert into limit_requests(id,account_id,requested_by,per_operation,daily,status,decided_by,decided_at,decision_reason) values (?,?,?,2000,6000,'APPROVED',?,clock_timestamp()-interval '1 hour','Histórico')",request,account,client,manager);
        });
        config.target("latest").load().migrate();
        assertThat(old.queryForObject("select count(*) from ledger_postings",Integer.class)).isEqualTo(2);
        assertThat(old.queryForObject("select actor_id from audit_events where resource_id=? and origin='BACKFILL'",java.util.UUID.class,op)).isEqualTo(manager);
        assertThat(old.queryForObject("select count(*) from audit_events e join ledger_operations o on o.id=e.resource_id where e.occurred_at=o.created_at",Integer.class)).isEqualTo(1);
        assertThat(old.queryForObject("select result from audit_events where resource_id=?",String.class,request)).isEqualTo("APPROVED");
        assertThat(old.queryForObject("select count(*) from reconciliation_issues",Integer.class)).isZero();
    }

}
