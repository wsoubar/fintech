package br.com.wsoubar.fintech.transfers;

import io.swagger.v3.oas.annotations.media.Schema;
import br.com.wsoubar.fintech.ledger.FinancialIdempotency;
import br.com.wsoubar.fintech.ledger.LedgerService;
import br.com.wsoubar.fintech.ledger.Money;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TransferService {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Sao_Paulo");
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final JdbcTemplate jdbc;
    private final FinancialIdempotency idempotency;
    private final LedgerService ledger;
    private final PixKeyService keys;
    private final TransactionTemplate transaction;
    private final br.com.wsoubar.fintech.fraud.AttemptCounter counter;

    public TransferService(JdbcTemplate jdbc, FinancialIdempotency idempotency, LedgerService ledger,
                           PixKeyService keys, PlatformTransactionManager manager, br.com.wsoubar.fintech.fraud.AttemptCounter counter, io.micrometer.core.instrument.MeterRegistry metrics) {
        this.metrics=metrics;
        this.counter=counter; this.jdbc=jdbc; this.idempotency=idempotency; this.ledger=ledger; this.keys=keys;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(20);
    }

    @Schema(name="TransferServiceReceipt")
    public record Receipt(UUID id, String status, UUID sourceAccountId, UUID destinationAccountId,
                          UUID destinationKey, String amount, String description, Instant createdAt) {}
    private record Account(UUID id, UUID owner, UUID ledger, String status,
                           BigDecimal perOperation, BigDecimal daily) {}

    public Receipt transfer(UUID actor, PixKey destinationKey, Money money, String description, UUID requestKey) {
        return measured(() -> transferWithRetry(actor,destinationKey,money,description,requestKey));
    }

    private Receipt measured(java.util.function.Supplier<Receipt> call) {
        long start=System.nanoTime();
        String outcome="FAILED";
        try {
            Receipt receipt=call.get(); outcome=receipt.status(); return receipt;
        } finally {
            metrics.timer("fintech.transfers","result",outcome).record(System.nanoTime()-start,java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private Receipt transferWithRetry(UUID actor, PixKey destinationKey, Money money, String description, UUID requestKey) {
        String detail = description == null ? "" : description.trim();
        if (detail.length()>500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Descrição excede 500 caracteres");
        String digest = hash(destinationKey.value().toString(),money.amount().toPlainString(),detail);
        for (int attempt=1; attempt<=3; attempt++) {
            try {
                return Objects.requireNonNull(transaction.execute(status ->
                    execute(actor,destinationKey,money,detail,requestKey,digest,null)));
            } catch (RuntimeException ex) {
                if (!retryable(ex)) throw ex;
                metrics.counter("fintech.transfers.retries").increment();
                if (attempt==3)
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Conflito temporário; tente novamente com a mesma Idempotency-Key");
                try { Thread.sleep(25L*attempt); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Operação interrompida");
                }
            }
        }
        throw new IllegalStateException("Tentativas esgotadas");
    }

    // Usado pelo worker dentro de um savepoint, com o lock do agendamento na transação externa.
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY, noRollbackFor = org.springframework.web.server.ResponseStatusException.class)
    public Receipt scheduled(UUID actor, PixKey key, Money money, String description, UUID occurrence) {
        String detail = description == null ? "" : description.trim();
        return measured(() -> execute(actor,key,money,detail,occurrence,
            hash(key.value().toString(),money.amount().toPlainString(),detail),null));
    }

    private Receipt execute(UUID actor, PixKey destinationKey, Money money, String description,
                            UUID requestKey, String digest, UUID approvedCase) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
        jdbc.execute("set local lock_timeout = '3s'");
        if(requestKey==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Idempotency-Key obrigatória");
        var prior=jdbc.query("select operation_id from financial_idempotency where actor_id=? and kind='TRANSFER' and request_key=?",
            (rs,n)->rs.getObject(1,UUID.class),actor,requestKey);
        if(!prior.isEmpty()) { idempotency.reserveOrReplay(actor,"TRANSFER",requestKey,digest); return receipt(prior.getFirst()); }

        if(approvedCase==null) {
            var existing=jdbc.query("select id,payload_hash from fraud_cases where actor_id=? and request_key=?",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,requestKey);
            if(!existing.isEmpty()) {
                if(!digest.equals(existing.getFirst()[1])) throw new ResponseStatusException(HttpStatus.CONFLICT,"Chave usada com dados diferentes");
                metrics.counter("fintech.idempotency.replays","kind","FRAUD").increment();
                return caseReceipt(UUID.fromString(existing.getFirst()[0]));
            }
        }
        var sources = jdbc.query("""
            select a.id from customer_accounts a join app_users u on u.id=a.owner_id
            where a.owner_id=? and a.status='ACTIVE' and u.status='ACTIVE' and u.role='CLIENTE'
            """,(rs,n) -> (UUID)rs.getObject(1),actor);
        if (sources.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta ativa não encontrada");
        UUID sourceId = sources.getFirst();
        UUID destinationId = keys.resolve(destinationKey).accountId();
        if (sourceId.equals(destinationId))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,"Origem e destino devem ser distintos");

        // A ordenação é a do PostgreSQL em TODOS os fluxos que bloqueiam duas contas.
        long lockStart=System.nanoTime();
        var accounts = jdbc.query("""
            select id,owner_id,ledger_account_id,status,transfer_limit_per_operation,transfer_limit_daily
            from customer_accounts where id in (?,?) order by id for update
            """, (rs,n) -> new Account((UUID)rs.getObject(1),(UUID)rs.getObject(2),(UUID)rs.getObject(3),
                rs.getString(4),rs.getBigDecimal(5),rs.getBigDecimal(6)),sourceId,destinationId);
        metrics.timer("fintech.transfers.account.lock").record(System.nanoTime()-lockStart,java.util.concurrent.TimeUnit.NANOSECONDS);
        if (accounts.size()!=2 || accounts.stream().anyMatch(a -> !"ACTIVE".equals(a.status())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Conta indisponível para transferência");
        Account source = accounts.stream().filter(a -> a.id().equals(sourceId)).findFirst().orElseThrow();
        Account destination = accounts.stream().filter(a -> a.id().equals(destinationId)).findFirst().orElseThrow();
        if (!source.owner().equals(actor))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta não encontrada");
        var currentKey = jdbc.query("""
            select account_id from pix_keys where key=? and removed_at is null for share
            """,(rs,n) -> (UUID)rs.getObject(1),destinationKey.value());
        if (currentKey.isEmpty() || !destinationId.equals(currentKey.getFirst()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Chave ativa não encontrada");

        var committed=jdbc.query("select operation_id from financial_idempotency where actor_id=? and kind='TRANSFER' and request_key=?",
            (rs,n)->rs.getObject(1,UUID.class),actor,requestKey);
        if(!committed.isEmpty()) { idempotency.reserveOrReplay(actor,"TRANSFER",requestKey,digest); return receipt(committed.getFirst()); }
        if(approvedCase==null) {
            var cases=jdbc.query("select id,payload_hash from fraud_cases where actor_id=? and request_key=?",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2)},actor,requestKey);
            if(!cases.isEmpty()) {
                if(!digest.equals(cases.getFirst()[1])) throw new ResponseStatusException(HttpStatus.CONFLICT,"Chave usada com dados diferentes");
                metrics.counter("fintech.idempotency.replays","kind","FRAUD").increment();
                return caseReceipt(UUID.fromString(cases.getFirst()[0]));
            }
        }
        long attempts=approvedCase==null ? counter.increment(actor) : 0;
        if(attempts>20) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Excesso de tentativas; aguarde a janela de 60 segundos");
        // Conta bloqueada: todas as saídas consultam a mesma reserva persistida.
        BigDecimal available=ledger.available(source.ledger());
        if(approvedCase!=null) available=available.add(money.amount());
        if (available.compareTo(money.amount())<0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,"Saldo insuficiente");
        if (money.amount().compareTo(source.perOperation())>0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,"Limite por operação excedido");
        Instant executedAt = jdbc.queryForObject("select clock_timestamp()",
            (rs,n) -> rs.getTimestamp(1).toInstant());
        var day = executedAt.atZone(BUSINESS_ZONE).toLocalDate();
        Instant dayStart = day.atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant dayEnd = day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        BigDecimal used = jdbc.queryForObject("""
            select coalesce(sum(amount),0) from ledger_operations
            where kind='TRANSFER' and account_id=? and created_at>=? and created_at<?
            """,BigDecimal.class,sourceId,Timestamp.from(dayStart),Timestamp.from(dayEnd));
        BigDecimal held=jdbc.queryForObject("select coalesce(sum(amount),0) from fraud_cases where source_account_id=? and status='PENDING' and (cast(? as uuid) is null or id<>?)",
            BigDecimal.class,sourceId,approvedCase,approvedCase);
        if (used.add(held).add(money.amount()).compareTo(source.daily())>0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,"Limite diário excedido");

        if(approvedCase==null) {
            BigDecimal average=jdbc.queryForObject("select coalesce(avg(amount),0) from ledger_operations where kind='TRANSFER' and account_id=? and created_at>=?",
                BigDecimal.class,sourceId,Timestamp.from(executedAt.minusSeconds(30L*86400)));
            int history=jdbc.queryForObject("select count(*) from ledger_operations where kind='TRANSFER' and account_id=? and created_at>=?",
                Integer.class,sourceId,Timestamp.from(executedAt.minusSeconds(30L*86400)));
            boolean known=Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from ledger_operations where kind='TRANSFER' and account_id=? and destination_account_id=?)",
                Boolean.class,sourceId,destinationId));
            String rules=br.com.wsoubar.fintech.fraud.FraudRules.evaluate(money.amount(),average,history,known,attempts,executedAt);
            if(!rules.isEmpty()) {
                UUID caseId=UUID.randomUUID();
                jdbc.update("""
                    insert into fraud_cases(id,actor_id,request_key,payload_hash,source_account_id,destination_account_id,destination_key,amount,description,rules)
                    values (?,?,?,?,?,?,?,?,?,?)
                    """,caseId,actor,requestKey,digest,sourceId,destinationId,destinationKey.value(),money.amount(),description,rules);
                return caseReceipt(caseId);
            }
        }
        UUID replay=idempotency.reserveOrReplay(actor,"TRANSFER",requestKey,digest);
        if(replay!=null) return receipt(replay);
        UUID operation = UUID.randomUUID();
        jdbc.update("""
            insert into ledger_operations
            (id,kind,account_id,destination_account_id,destination_key,actor_id,amount,reason,created_at)
            values (?,'TRANSFER',?,?,?,?,?,?,?)
            """,operation,sourceId,destinationId,destinationKey.value(),actor,money.amount(),
                description.isEmpty() ? "Transferência Pix simulada" : description,Timestamp.from(executedAt));
        posting(operation,source.ledger(),"DEBIT",money.amount(),executedAt);
        posting(operation,destination.ledger(),"CREDIT",money.amount(),executedAt);
        idempotency.complete(actor,"TRANSFER",requestKey,operation);
        return receipt(operation);
    }

    private void posting(UUID operation, UUID account, String side, BigDecimal amount, Instant at) {
        jdbc.update("""
            insert into ledger_postings(id,operation_id,ledger_account_id,side,amount,created_at)
            values (?,?,?,?,?,?)
            """,UUID.randomUUID(),operation,account,side,amount,Timestamp.from(at));
    }

    public Receipt visibleReceipt(UUID id, UUID actor, boolean privileged) {
        var cases=jdbc.query("select id from fraud_cases where id=? and (? or actor_id=?)",(rs,n)->rs.getObject(1,UUID.class),id,privileged,actor);
        if(!cases.isEmpty()) return caseReceipt(id);
        Integer visible = jdbc.queryForObject("""
            select count(*) from ledger_operations o
            join customer_accounts a on a.id=o.account_id
            join customer_accounts b on b.id=o.destination_account_id
            where o.id=? and o.kind='TRANSFER' and (? or a.owner_id=? or b.owner_id=?)
            """,Integer.class,id,privileged,actor,actor);
        if (visible==null || visible==0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Transferência não encontrada");
        return receipt(id);
    }

    public Receipt caseReceipt(UUID id) {
        return jdbc.queryForObject("select * from fraud_cases where id=?",(rs,n) -> {
            UUID op=rs.getObject("operation_id",UUID.class);
            if(op!=null) return receipt(op);
            return new Receipt(id,rs.getString("status").equals("PENDING") ? "AWAITING_REVIEW" : rs.getString("status"),
                rs.getObject("source_account_id",UUID.class),rs.getObject("destination_account_id",UUID.class),
                rs.getObject("destination_key",UUID.class),rs.getBigDecimal("amount").toPlainString(),
                rs.getString("description"),rs.getTimestamp("created_at").toInstant());
        },id);
    }

    public Receipt decideFraud(UUID id, UUID manager, boolean approve, String reason) {
        if(manager==null) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Analista obrigatório");
        if(reason==null || reason.isBlank() || reason.strip().length()>500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Motivo de 1 a 500 caracteres obrigatório");
        return measured(() -> transaction.execute(tx -> decideLocked(id,manager,approve,reason.strip())));
    }

    private Receipt decideLocked(UUID id, UUID manager, boolean approve, String reason) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,manager);
        if(manager!=null && !Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from fraud_reviewers r join app_users u on u.id=r.user_id
            where u.id=? and u.role='GERENTE' and u.status='ACTIVE')
            """,Boolean.class,manager))) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Permissão de análise de fraude exigida");
        var rows=jdbc.queryForList("select * from fraud_cases where id=?",id);
        if(rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Caso não encontrado");
        var initial=rows.getFirst();
        jdbc.query("select id from customer_accounts where id in (?,?) order by id for update",
            (rs,n)->rs.getObject(1,UUID.class),initial.get("source_account_id"),initial.get("destination_account_id"));
        var c=jdbc.queryForMap("select *,expires_at<=clock_timestamp() as expired from fraud_cases where id=? for update",id);
        if(!"PENDING".equals(c.get("status"))) return caseReceipt(id);
        boolean expired=Boolean.TRUE.equals(c.get("expired"));
        Receipt result=null;
        if(approve && !expired) result=execute((UUID)c.get("actor_id"),new PixKey((UUID)c.get("destination_key")),
            Money.parse(c.get("amount").toString()),(String)c.get("description"),(UUID)c.get("request_key"),(String)c.get("payload_hash"),id);
        String state=expired ? "EXPIRED" : approve ? "APPROVED" : "REJECTED";
        jdbc.update("update fraud_cases set status=?,operation_id=?,decided_by=?,decided_at=clock_timestamp(),decision_reason=? where id=?",
            state,result==null ? null : result.id(),expired ? null : manager,expired ? "Prazo de análise expirado" : reason,id);
        jdbc.update("""
            update transfer_schedules set status=?,operation_id=?,failure=?,updated_at=clock_timestamp()
            where fraud_case_id=? and status='REVIEW'
            """,result==null ? "FAILED" : "COMPLETED",result==null ? null : result.id(),result==null ? state : null,id);
        return caseReceipt(id);
    }

    public boolean expireFraud() {
        var ids=jdbc.query("select id from fraud_cases where status='PENDING' and expires_at<=clock_timestamp() order by expires_at,id limit 1",
            (rs,n)->rs.getObject(1,UUID.class));
        if(ids.isEmpty()) return false;
        transaction.execute(tx -> decideLocked(ids.getFirst(),null,false,"Prazo de análise expirado"));
        return true;
    }

    private Receipt receipt(UUID id) {
        return jdbc.queryForObject("""
            select id,account_id,destination_account_id,destination_key,amount,reason,created_at
            from ledger_operations where id=? and kind='TRANSFER'
            """,(rs,n) -> new Receipt((UUID)rs.getObject(1),"COMPLETED",(UUID)rs.getObject(2),
                (UUID)rs.getObject(3),(UUID)rs.getObject(4),rs.getBigDecimal(5).toPlainString(),
                rs.getString(6),rs.getTimestamp(7).toInstant()),id);
    }

    private static boolean retryable(Throwable error) {
        for (Throwable cause=error; cause!=null; cause=cause.getCause()) {
            if (cause instanceof SQLException sql &&
                ("40001".equals(sql.getSQLState()) || "40P01".equals(sql.getSQLState())
                    || "55P03".equals(sql.getSQLState()))) return true;
        }
        return false;
    }

    private static String hash(String... parts) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
