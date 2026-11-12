package br.com.wsoubar.fintech.ledger;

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
    public LedgerService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Receipt(UUID id, String kind, UUID accountId, String amount,
                          UUID reversalOf, Instant createdAt) {}

    @Transactional
    public Receipt deposit(UUID actor, UUID accountId, Money money, String reason, UUID key) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty() || normalized.length() > 500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Justificativa inválida");
        String digest = hash(accountId + "|" + money.amount() + "|" + normalized);
        Receipt replay = reserveOrReplay(actor, "DEPOSIT", key, digest);
        if (replay != null) return replay;
        UUID ledger = activeLedger(accountId);
        UUID op = UUID.randomUUID();
        jdbc.update("insert into ledger_operations(id,kind,account_id,actor_id,amount,reason) values (?,'DEPOSIT',?,?,?,?)",
            op, accountId, actor, money.amount(), normalized);
        posting(op, CLEARING, "DEBIT", money.amount());
        posting(op, ledger, "CREDIT", money.amount());
        complete(actor, "DEPOSIT", key, op);
        return receipt(op);
    }

    @Transactional
    public Receipt reverse(UUID actor, UUID originalId, String reason, UUID key) {
        String normalized = reason == null ? "" : reason.trim();
        if (normalized.isEmpty() || normalized.length() > 500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Justificativa inválida");
        String digest = hash(originalId + "|" + normalized);
        Receipt replay = reserveOrReplay(actor, "REVERSAL", key, digest);
        if (replay != null) return replay;
        var originals = jdbc.query("select account_id,amount from ledger_operations where id=? and kind='DEPOSIT'",
            (rs,n) -> new Original((UUID)rs.getObject(1),rs.getBigDecimal(2)),originalId);
        if (originals.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Depósito não encontrado");
        Original original = originals.getFirst();
        UUID ledger = activeLedger(original.accountId());
        Integer reversals = jdbc.queryForObject("select count(*) from ledger_operations where reversal_of=?",
            Integer.class, originalId);
        if (reversals != null && reversals > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito já estornado");
        if (balance(ledger).compareTo(original.amount()) < 0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Saldo insuficiente para estorno");
        UUID op = UUID.randomUUID();
        try {
            jdbc.update("insert into ledger_operations(id,kind,account_id,actor_id,amount,reason,reversal_of) values (?,'REVERSAL',?,?,?,?,?)",
                op, original.accountId(), actor, original.amount(), normalized, originalId);
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito já estornado");
        }
        posting(op, ledger, "DEBIT", original.amount());
        posting(op, CLEARING, "CREDIT", original.amount());
        complete(actor, "REVERSAL", key, op);
        return receipt(op);
    }

    private record Original(UUID accountId, BigDecimal amount) {}

    private Receipt reserveOrReplay(UUID actor, String kind, UUID key, String digest) {
        if (key == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key obrigatória");
        int inserted = jdbc.update("insert into financial_idempotency(actor_id,kind,request_key,payload_hash) values (?,?,?,?) on conflict do nothing",
            actor, kind, key, digest);
        if (inserted == 1) return null;
        var rows = jdbc.query("select payload_hash,operation_id from financial_idempotency where actor_id=? and kind=? and request_key=?",
            (rs,n) -> new Replay(rs.getString(1), (UUID)rs.getObject(2)),actor,kind,key);
        if (rows.isEmpty()) throw new IllegalStateException("Idempotency result unavailable");
        Replay row = rows.getFirst();
        if (!row.digest().equals(digest))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chave usada com dados diferentes");
        if (row.operationId() == null) throw new IllegalStateException("Incomplete idempotency result");
        return receipt(row.operationId());
    }
    private record Replay(String digest, UUID operationId) {}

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
    private void complete(UUID actor, String kind, UUID key, UUID op) {
        jdbc.update("update financial_idempotency set operation_id=? where actor_id=? and kind=? and request_key=?",
            op, actor, kind, key);
    }
    public BigDecimal balance(UUID ledger) {
        return jdbc.queryForObject("select coalesce(sum(case when side='CREDIT' then amount else -amount end),0) from ledger_postings where ledger_account_id=?",
            BigDecimal.class, ledger).setScale(2);
    }
    public Receipt receipt(UUID id) {
        return jdbc.queryForObject("select id,kind,account_id,amount,reversal_of,created_at from ledger_operations where id=?",
            (rs,n) -> new Receipt((UUID)rs.getObject(1),rs.getString(2),(UUID)rs.getObject(3),
                rs.getBigDecimal(4).toPlainString(),(UUID)rs.getObject(5),rs.getTimestamp(6).toInstant()), id);
    }
    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
