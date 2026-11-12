package br.com.wsoubar.fintech.transfers;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PixKeyService {
    private final JdbcTemplate jdbc;
    public PixKeyService(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public record KeyView(UUID key, UUID accountId, Instant createdAt) {}

    @Transactional
    public KeyView create(UUID actor) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
        var accounts = jdbc.query("""
            select id from customer_accounts where owner_id=? and status='ACTIVE' for update
            """, (rs,n) -> (UUID)rs.getObject(1), actor);
        if (accounts.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta ativa não encontrada");
        UUID account = accounts.getFirst();
        var existing = jdbc.query("""
            select key,account_id,created_at from pix_keys where account_id=? and removed_at is null
            """, (rs,n) -> new KeyView((UUID)rs.getObject(1),(UUID)rs.getObject(2),rs.getTimestamp(3).toInstant()),account);
        if (!existing.isEmpty()) return existing.getFirst();
        UUID key = UUID.randomUUID();
        jdbc.update("insert into pix_keys(key,account_id) values (?,?)",key,account);
        return resolve(new PixKey(key));
    }

    public List<KeyView> mine(UUID actor) {
        return jdbc.query("""
            select k.key,k.account_id,k.created_at from pix_keys k
            join customer_accounts a on a.id=k.account_id
            where a.owner_id=? and k.removed_at is null and a.status='ACTIVE'
            order by k.created_at,k.key
            """, (rs,n) -> new KeyView((UUID)rs.getObject(1),(UUID)rs.getObject(2),rs.getTimestamp(3).toInstant()),actor);
    }

    public KeyView resolve(PixKey key) {
        var rows = jdbc.query("""
            select k.key,k.account_id,k.created_at from pix_keys k
            join customer_accounts a on a.id=k.account_id
            where k.key=? and k.removed_at is null and a.status='ACTIVE'
            """, (rs,n) -> new KeyView((UUID)rs.getObject(1),(UUID)rs.getObject(2),rs.getTimestamp(3).toInstant()),key.value());
        if (rows.isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Chave ativa não encontrada");
        return rows.getFirst();
    }
}
