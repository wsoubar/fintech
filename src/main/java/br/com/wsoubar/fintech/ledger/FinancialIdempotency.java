package br.com.wsoubar.fintech.ledger;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Component
public class FinancialIdempotency {
    private final io.micrometer.core.instrument.MeterRegistry metrics;
    private final JdbcTemplate jdbc;
    public FinancialIdempotency(JdbcTemplate jdbc, io.micrometer.core.instrument.MeterRegistry metrics) { this.jdbc = jdbc; this.metrics=metrics; }

    // Retorna null apenas quando esta transação adquiriu a chave.
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID reserveOrReplay(UUID actor, String kind, UUID key, String digest) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
        if (key == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key obrigatória");
        int inserted = jdbc.update("""
            insert into financial_idempotency(actor_id,kind,request_key,payload_hash)
            values (?,?,?,?) on conflict do nothing
            """, actor, kind, key, digest);
        if (inserted == 1) return null;
        var rows = jdbc.query("""
            select payload_hash,operation_id from financial_idempotency
            where actor_id=? and kind=? and request_key=?
            """, (rs,n) -> new Replay(rs.getString(1), (UUID)rs.getObject(2)), actor,kind,key);
        if (rows.isEmpty() || rows.getFirst().operationId() == null)
            throw new IllegalStateException("Resultado idempotente incompleto");
        Replay row = rows.getFirst();
        if (!row.digest().equals(digest))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Chave usada com dados diferentes");
        metrics.counter("fintech.idempotency.replays","kind",kind).increment();
        return row.operationId();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(UUID actor, String kind, UUID key, UUID operation) {
        int updated = jdbc.update("""
            update financial_idempotency set operation_id=?
            where actor_id=? and kind=? and request_key=?
            """, operation,actor,kind,key);
        if (updated != 1) throw new IllegalStateException("Chave idempotente não adquirida");
    }

    private record Replay(String digest, UUID operationId) {}
}
