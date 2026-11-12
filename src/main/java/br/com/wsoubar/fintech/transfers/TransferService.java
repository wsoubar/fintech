package br.com.wsoubar.fintech.transfers;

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
    private final JdbcTemplate jdbc;
    private final FinancialIdempotency idempotency;
    private final LedgerService ledger;
    private final PixKeyService keys;
    private final TransactionTemplate transaction;

    public TransferService(JdbcTemplate jdbc, FinancialIdempotency idempotency, LedgerService ledger,
                           PixKeyService keys, PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.idempotency=idempotency; this.ledger=ledger; this.keys=keys;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(20);
    }

    public record Receipt(UUID id, String status, UUID sourceAccountId, UUID destinationAccountId,
                          UUID destinationKey, String amount, String description, Instant createdAt) {}
    private record Account(UUID id, UUID owner, UUID ledger, String status,
                           BigDecimal perOperation, BigDecimal daily) {}

    public Receipt transfer(UUID actor, PixKey destinationKey, Money money, String description, UUID requestKey) {
        String detail = description == null ? "" : description.trim();
        if (detail.length()>500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Descrição excede 500 caracteres");
        String digest = hash(destinationKey.value().toString(),money.amount().toPlainString(),detail);
        for (int attempt=1; attempt<=3; attempt++) {
            try {
                return Objects.requireNonNull(transaction.execute(status ->
                    execute(actor,destinationKey,money,detail,requestKey,digest)));
            } catch (RuntimeException ex) {
                if (!retryable(ex)) throw ex;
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
        return execute(actor,key,money,detail,occurrence,
            hash(key.value().toString(),money.amount().toPlainString(),detail));
    }

    private Receipt execute(UUID actor, PixKey destinationKey, Money money, String description,
                            UUID requestKey, String digest) {
        jdbc.execute("set local lock_timeout = '3s'");
        UUID replay = idempotency.reserveOrReplay(actor,"TRANSFER",requestKey,digest);
        if (replay != null) return receipt(replay);

        var sources = jdbc.query("""
            select a.id from customer_accounts a join app_users u on u.id=a.owner_id
            where a.owner_id=? and a.status='ACTIVE' and u.status='ACTIVE' and u.role='CLIENTE'
            """,(rs,n) -> (UUID)rs.getObject(1),actor);
        if (sources.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta ativa não encontrada");
        UUID sourceId = sources.getFirst();
        UUID destinationId = keys.resolve(destinationKey).accountId();
        if (sourceId.equals(destinationId))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Origem e destino devem ser distintos");

        // A ordenação é a do PostgreSQL em TODOS os fluxos que bloqueiam duas contas.
        var accounts = jdbc.query("""
            select id,owner_id,ledger_account_id,status,transfer_limit_per_operation,transfer_limit_daily
            from customer_accounts where id in (?,?) order by id for update
            """, (rs,n) -> new Account((UUID)rs.getObject(1),(UUID)rs.getObject(2),(UUID)rs.getObject(3),
                rs.getString(4),rs.getBigDecimal(5),rs.getBigDecimal(6)),sourceId,destinationId);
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

        if (ledger.balance(source.ledger()).compareTo(money.amount())<0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Saldo insuficiente");
        if (money.amount().compareTo(source.perOperation())>0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Limite por operação excedido");
        Instant executedAt = jdbc.queryForObject("select clock_timestamp()",
            (rs,n) -> rs.getTimestamp(1).toInstant());
        var day = executedAt.atZone(BUSINESS_ZONE).toLocalDate();
        Instant dayStart = day.atStartOfDay(BUSINESS_ZONE).toInstant();
        Instant dayEnd = day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        BigDecimal used = jdbc.queryForObject("""
            select coalesce(sum(amount),0) from ledger_operations
            where kind='TRANSFER' and account_id=? and created_at>=? and created_at<?
            """,BigDecimal.class,sourceId,Timestamp.from(dayStart),Timestamp.from(dayEnd));
        if (used.add(money.amount()).compareTo(source.daily())>0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Limite diário excedido");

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
