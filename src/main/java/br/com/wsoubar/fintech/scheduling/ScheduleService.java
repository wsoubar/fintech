package br.com.wsoubar.fintech.scheduling;

import br.com.wsoubar.fintech.ledger.Money;
import br.com.wsoubar.fintech.transfers.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ScheduleService {
    private final JdbcTemplate jdbc;
    private final TransferService transfers;
    private final TransactionTemplate transaction;
    private final TransactionTemplate nested;
    public ScheduleService(JdbcTemplate jdbc, TransferService transfers, PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.transfers=transfers;
        transaction=new TransactionTemplate(manager);
        transaction.setTimeout(25);
        nested=new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }
    public record View(UUID id, UUID destinationKey, String amount, String description,
                       Instant dueAt, String status, UUID operationId, String failure, UUID fraudCaseId) {}
    private org.springframework.jdbc.core.RowMapper<View> mapper() {
        return (rs,n) -> new View(rs.getObject("id",UUID.class),rs.getObject("destination_key",UUID.class),
            rs.getBigDecimal("amount").toPlainString(),rs.getString("description"),
            rs.getTimestamp("due_at").toInstant(),rs.getString("status"),
            rs.getObject("operation_id",UUID.class),rs.getString("failure"),rs.getObject("fraud_case_id",UUID.class));
    }
    public View create(UUID actor, PixKey key, Money money, String description, Instant due) {
        String detail=description==null ? "" : description.trim();
        if(due==null || !due.isAfter(Instant.now()) || detail.length()>500)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Data futura e descrição de até 500 caracteres exigidas");
        UUID id=UUID.randomUUID();
        return transaction.execute(s -> {
            br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
            jdbc.update("""
                insert into transfer_schedules(id,actor_id,destination_key,amount,description,due_at)
                select ?,?,?,?,?,? where exists (
                  select 1 from customer_accounts a join app_users u on u.id=a.owner_id
                  where a.owner_id=? and a.status='ACTIVE' and u.status='ACTIVE' and u.role='CLIENTE')
                """,id,actor,key.value(),money.amount(),detail,Timestamp.from(due),actor);
            return get(actor,id);
        });
    }
    public View get(UUID actor, UUID id) {
        return jdbc.query("select * from transfer_schedules where id=? and actor_id=?",mapper(),id,actor)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Agendamento não encontrado"));
    }
    public List<View> list(UUID actor) {
        return jdbc.query("select * from transfer_schedules where actor_id=? order by due_at,id limit 100",mapper(),actor);
    }
    public View cancel(UUID actor, UUID id) {
        return transaction.execute(s -> {
            br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
            var rows=jdbc.query("select * from transfer_schedules where id=? and actor_id=? for update",mapper(),id,actor);
            if(rows.isEmpty()) return get(actor,id);
            String state=rows.getFirst().status();
            if(!state.equals("PENDING") && !state.equals("CANCELLED"))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Execução já decidida");
            jdbc.update("update transfer_schedules set status='CANCELLED',updated_at=clock_timestamp() where id=?",id);
            return get(actor,id);
        });
    }
    public boolean runOne() {
        return Boolean.TRUE.equals(transaction.execute(s -> {
            var ids=jdbc.query("""
                select id,actor_id from transfer_schedules where status='PENDING' and due_at<=clock_timestamp()
                order by due_at,id limit 1 for update skip locked
                """,(rs,n) -> new UUID[]{rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)});
            if(ids.isEmpty()) return false;
            UUID id=ids.getFirst()[0], actor=ids.getFirst()[1];
            br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,actor);
            View v=get(actor,id);
            try {
                var receipt=nested.execute(savepoint -> transfers.scheduled(actor,new PixKey(v.destinationKey()),
                    Money.parse(v.amount()),v.description(),id));
                if(receipt.status().equals("AWAITING_REVIEW"))
                    jdbc.update("update transfer_schedules set status='REVIEW',fraud_case_id=?,updated_at=clock_timestamp() where id=?",receipt.id(),id);
                else if(receipt.status().equals("COMPLETED"))
                    jdbc.update("update transfer_schedules set status='COMPLETED',operation_id=?,updated_at=clock_timestamp() where id=?",receipt.id(),id);
                else jdbc.update("update transfer_schedules set status='FAILED',fraud_case_id=?,failure=?,updated_at=clock_timestamp() where id=?",
                    receipt.id(),receipt.status(),id);
            } catch(ResponseStatusException ex) {
                if(ex.getStatusCode().value()>=500) throw ex;
                jdbc.update("update transfer_schedules set status='FAILED',failure=?,updated_at=clock_timestamp() where id=?",
                    ex.getReason(),id);
            }
            return true;
        }));
    }
}
