package br.com.wsoubar.fintech.operations;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OperationalMonitor {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final MeterRegistry metrics;
    private final AtomicReference<Map<String,Double>> snapshot=new AtomicReference<>(Map.of("reconciliation.last.success.timestamp",0d));
    public OperationalMonitor(JdbcTemplate jdbc,PlatformTransactionManager manager,MeterRegistry metrics) {
        this.jdbc=jdbc; this.metrics=metrics;
        transaction=new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        transaction.setTimeout(15);
        for(String name:List.of("reconciliation.issues","reconciliation.last.success.timestamp","outbox.oldest.seconds",
            "schedules.overdue.seconds","reserves.expired","database.lock.waiters","database.lock.oldest.seconds",
            "database.deadlocks","events.failures"))
            metrics.gauge("fintech."+name,snapshot,s->s.get().getOrDefault(name,Double.NaN));
    }
    public Map<String,Double> refresh() {
        try {
            Map<String,Double> result=transaction.execute(tx -> {
                var values=new HashMap<String,Double>();
                values.put("reconciliation.issues",scalar("select count(*) from reconciliation_issues"));
                jdbc.update("insert into reconciliation_runs(issues) values (?)",values.get("reconciliation.issues").longValue());
                values.put("reconciliation.last.success.timestamp",scalar("select extract(epoch from clock_timestamp())"));
                values.put("outbox.oldest.seconds",scalar("select coalesce(extract(epoch from clock_timestamp()-min(created_at)),0) from event_outbox where published_at is null"));
                values.put("schedules.overdue.seconds",scalar("select greatest(coalesce(extract(epoch from clock_timestamp()-min(due_at)),0),0) from transfer_schedules where status='PENDING'"));
                values.put("reserves.expired",scalar("select count(*) from fraud_cases where status='PENDING' and expires_at<=clock_timestamp()"));
                values.put("database.lock.waiters",scalar("select count(*) from pg_stat_activity where datname=current_database() and usename=current_user and wait_event_type='Lock'"));
                values.put("database.lock.oldest.seconds",scalar("select coalesce(extract(epoch from clock_timestamp()-min(query_start)),0) from pg_stat_activity where datname=current_database() and usename=current_user and wait_event_type='Lock'"));
                values.put("database.deadlocks",scalar("select deadlocks from pg_stat_database where datname=current_database()"));
                values.put("events.failures",scalar("select count(*) from event_failures"));
                return Map.copyOf(values);
            });
            snapshot.set(Objects.requireNonNull(result));
            return result;
        } catch(RuntimeException ex) {
            metrics.counter("fintech.reconciliation.failures").increment();
            throw ex;
        }
    }
    private double scalar(String sql) { return Objects.requireNonNull(jdbc.queryForObject(sql,Double.class)); }
}
