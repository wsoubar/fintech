package br.com.wsoubar.fintech.limits;

import io.swagger.v3.oas.annotations.media.Schema;
import br.com.wsoubar.fintech.ledger.Money;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LimitService {
    private final JdbcTemplate jdbc;
    public LimitService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Schema(name="LimitServiceRequest")
    public record Request(UUID id, UUID accountId, String perOperation, String daily,
                          String status, Instant createdAt, UUID decidedBy, Instant decidedAt,
                          String decisionReason) {}
    private record Account(UUID id, BigDecimal perOperation, BigDecimal daily) {}

    @Transactional
    public Request create(UUID user, Money perOperation, Money daily) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,user);
        var accounts = jdbc.query("""
            select id,transfer_limit_per_operation,transfer_limit_daily from customer_accounts
            where owner_id=? and status='ACTIVE' for update
            """, (rs,n) -> new Account(rs.getObject(1,UUID.class),rs.getBigDecimal(2),rs.getBigDecimal(3)),user);
        if (accounts.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta ativa não encontrada");
        Account account = accounts.getFirst();
        if (perOperation.amount().compareTo(account.perOperation())<0 ||
            daily.amount().compareTo(account.daily())<0 ||
            daily.amount().compareTo(perOperation.amount())<0 ||
            (perOperation.amount().compareTo(account.perOperation())==0 &&
             daily.amount().compareTo(account.daily())==0))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,"Solicite um aumento sem reduzir o outro limite");
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update("""
            insert into limit_requests(id,account_id,requested_by,per_operation,daily)
            values (?,?,?,?,?) on conflict (account_id) where status='PENDING' do nothing
            """,id,account.id(),user,perOperation.amount(),daily.amount());
        if (inserted==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Já existe solicitação pendente");
        return get(id);
    }

    @Transactional
    public Request decide(UUID id, UUID manager, boolean approve, String reason) {
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,manager);
        Request request = get(id);
        var accounts = jdbc.query("""
            select id,transfer_limit_per_operation,transfer_limit_daily from customer_accounts
            where id=? and status='ACTIVE' for update
            """,(rs,n) -> new Account(rs.getObject(1,UUID.class),rs.getBigDecimal(2),rs.getBigDecimal(3)),request.accountId());
        if (accounts.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Conta indisponível");
        Account account = accounts.getFirst();
        BigDecimal per = new BigDecimal(request.perOperation()), daily = new BigDecimal(request.daily());
        if (approve && (per.compareTo(account.perOperation())<0 || daily.compareTo(account.daily())<0))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Limites atuais mudaram. Rejeite a solicitação.");
        int updated = jdbc.update("""
            update limit_requests set status=?,decided_by=?,decided_at=clock_timestamp(),decision_reason=?
            where id=? and status='PENDING'
            """,approve ? "APPROVED" : "REJECTED",manager,reason.strip(),id);
        if (updated==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Solicitação já decidida");
        if (approve) jdbc.update("""
            update customer_accounts set transfer_limit_per_operation=?,transfer_limit_daily=? where id=?
            """,per,daily,account.id());
        return get(id);
    }

    public List<Request> list(UUID owner) {
        return jdbc.query("""
            select * from limit_requests where (cast(? as uuid) is null or requested_by=?)
            order by created_at desc,id desc limit 100
            """,(rs,n) -> map(rs),owner,owner);
    }

    private Request get(UUID id) {
        var rows = jdbc.query("select * from limit_requests where id=?",(rs,n) -> map(rs),id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Solicitação não encontrada");
        return rows.getFirst();
    }

    private static Request map(ResultSet rs) throws SQLException {
        var decided = rs.getTimestamp("decided_at");
        return new Request(rs.getObject("id",UUID.class),rs.getObject("account_id",UUID.class),
            rs.getBigDecimal("per_operation").toPlainString(),rs.getBigDecimal("daily").toPlainString(),
            rs.getString("status"),rs.getTimestamp("created_at").toInstant(),rs.getObject("decided_by",UUID.class),
            decided==null ? null : decided.toInstant(),rs.getString("decision_reason"));
    }
}
