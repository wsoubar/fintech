package br.com.wsoubar.fintech.operations;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

public final class AuditContext {
    private static final ThreadLocal<UUID> CORRELATION = new ThreadLocal<>();
    private AuditContext() {}
    static void set(UUID id) { CORRELATION.set(id); }
    static void clear() { CORRELATION.remove(); }
    public static UUID correlation() {
        UUID id=CORRELATION.get();
        return id==null ? UUID.randomUUID() : id;
    }
    // set_config local exige a transação do negócio, evitando vazamento pelo pool.
    public static void database(JdbcTemplate jdbc, UUID actor) {
        jdbc.queryForObject("select set_config('app.correlation',?,true)",String.class,correlation().toString());
        jdbc.queryForObject("select set_config('app.actor',?,true)",String.class,actor==null ? "" : actor.toString());
    }
}
