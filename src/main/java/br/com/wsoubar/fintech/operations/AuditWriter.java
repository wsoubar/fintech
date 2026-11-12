package br.com.wsoubar.fintech.operations;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuditWriter {
    private final JdbcTemplate jdbc;
    public AuditWriter(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void http(UUID actor,String method,String route,int status,UUID correlation) {
        String verb=java.util.Set.of("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS").contains(method) ? method : "OTHER";
        jdbc.update("""
            insert into audit_events(actor_id,action,resource,result,correlation_id,origin)
            values (?,?,?,?,?,'HTTP')
            """,actor,"HTTP_"+verb,route,Integer.toString(status),correlation);
    }
}
