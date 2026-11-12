package br.com.wsoubar.fintech.ledger;

import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LedgerService {
    private static final UUID CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final JdbcTemplate jdbc;
    private final FinancialIdempotency idempotency;
    public LedgerService(JdbcTemplate jdbc, FinancialIdempotency idempotency) {
        this.jdbc = jdbc; this.idempotency = idempotency;
    }

    @Schema(name="LedgerServiceReceipt")
    public record Receipt(UUID id, String kind, UUID accountId, String amount,
                          UUID reversalOf, Instant createdAt, UUID destinationAccountId) {}

    @Transactional
    public Receipt deposit(UUID actor, UUID accountId, Money money, String reason, UUID key) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty() || normalized.length() > 500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Justificativa inválida");
        String digest = hash(accountId + "|" + money.amount() + "|" + normalized);
        UUID replay = idempotency.reserveOrReplay(actor, "DEPOSIT", key, digest);
        if (replay != null) return receipt(replay);
        UUID ledger = activeLedger(accountId);
        UUID op = UUID.randomUUID();
        jdbc.update("insert into ledger_operations(id,kind,account_id,actor_id,amount,reason) values (?,'DEPOSIT',?,?,?,?)",
            op, accountId, actor, money.amount(), normalized);
        posting(op, CLEARING, "DEBIT", money.amount());
        posting(op, ledger, "CREDIT", money.amount());
        idempotency.complete(actor, "DEPOSIT", key, op);
        return receipt(op);
    }

    @Transactional
    public Receipt reverse(UUID actor, UUID originalId, String reason, UUID key) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty() || normalized.length() > 500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Justificativa inválida");
        String digest = hash(originalId + "|" + normalized);
        UUID replay = idempotency.reserveOrReplay(actor, "REVERSAL", key, digest);
        if (replay != null) return receipt(replay);
        var originals = jdbc.query("select account_id,amount from ledger_operations where id=? and kind='DEPOSIT'",
            (rs,n) -> new Original((UUID)rs.getObject(1),rs.getBigDecimal(2)),originalId);
        if (originals.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Depósito não encontrado");
        Original original = originals.getFirst();
        UUID ledger = activeLedger(original.accountId());
        Integer reversals = jdbc.queryForObject("select count(*) from ledger_operations where reversal_of=?",
            Integer.class, originalId);
        if (reversals != null && reversals > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito já estornado");
        if (available(ledger).compareTo(original.amount()) < 0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Saldo insuficiente para estorno");
        UUID op = UUID.randomUUID();
        try {
            jdbc.update("insert into ledger_operations(id,kind,account_id,actor_id,amount,reason,reversal_of) values (?,'REVERSAL',?,?,?,?,?)",
                op, original.accountId(), actor, original.amount(), normalized, originalId);
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito já estornado");
        }
        posting(op, ledger, "DEBIT", original.amount());
        posting(op, CLEARING, "CREDIT", original.amount());
        idempotency.complete(actor, "REVERSAL", key, op);
        return receipt(op);
    }

    private record Original(UUID accountId, BigDecimal amount) {}

    private UUID activeLedger(UUID id) {
        var rows = jdbc.query("select ledger_account_id from customer_accounts where id=? and status='ACTIVE' for update",
            (rs,n) -> (UUID)rs.getObject(1), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta ativa não encontrada");
        return rows.getFirst();
    }

    private void posting(UUID op, UUID ledger, String side, BigDecimal amount) {
        jdbc.update("insert into ledger_postings(id,operation_id,ledger_account_id,side,amount) values (?,?,?,?,?)",
            UUID.randomUUID(), op, ledger, side, amount);
    }
    public BigDecimal balance(UUID ledger) {
        return jdbc.queryForObject("select coalesce(sum(case when side='CREDIT' then amount else -amount end),0) from ledger_postings where ledger_account_id=?",
            BigDecimal.class, ledger).setScale(2);
    }
    public BigDecimal reserved(UUID ledger) {
        return jdbc.queryForObject("""
            select coalesce(sum(f.amount),0) from fraud_cases f
            join customer_accounts a on a.id=f.source_account_id
            where a.ledger_account_id=? and f.status='PENDING'
            """,BigDecimal.class,ledger).setScale(2);
    }
    public BigDecimal available(UUID ledger) { return balance(ledger).subtract(reserved(ledger)); }
    public Receipt receipt(UUID id) {
        return jdbc.queryForObject("select id,kind,account_id,amount,reversal_of,created_at,destination_account_id from ledger_operations where id=?",
            (rs,n) -> new Receipt((UUID)rs.getObject(1),rs.getString(2),(UUID)rs.getObject(3),
                rs.getBigDecimal(4).toPlainString(),(UUID)rs.getObject(5),rs.getTimestamp(6).toInstant(),(UUID)rs.getObject(7)), id);
    }
    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
