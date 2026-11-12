package br.com.wsoubar.fintech.operations;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/audit-events")
public class AuditController {
    private final JdbcTemplate jdbc;
    public AuditController(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    @GetMapping public List<Map<String,Object>> list(@RequestParam(required=false) UUID correlation,
                                                    @RequestParam(defaultValue="100") int limit) {
        return jdbc.queryForList("""
            select * from audit_events where (cast(? as uuid) is null or correlation_id=?)
            order by occurred_at desc,id desc limit ?
            """,correlation,correlation,Math.clamp(limit,1,100));
    }
}
