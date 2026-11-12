package br.com.wsoubar.fintech.ledger;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Tag(name="Livro contábil")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1")
public class LedgerController {
    private final LedgerService ledger;
    private final JdbcTemplate jdbc;
    public LedgerController(LedgerService ledger, JdbcTemplate jdbc) {
        this.ledger = ledger; this.jdbc = jdbc;
    }

    @Operation(summary="Registrar depósito simulado", description="GERENTE. Valores fictícios; exige Idempotency-Key.")
    @PostMapping("/admin/simulated-deposits")
    @ResponseStatus(HttpStatus.CREATED)
    public LedgerService.Receipt deposit(@AuthenticationPrincipal Jwt jwt,
        @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Deposit request) {
        return ledger.deposit(UUID.fromString(jwt.getSubject()),request.accountId(),
            Money.parse(request.amount()),request.reason(),key);
    }

    @Operation(summary="Estornar depósito", description="GERENTE. Estorno compensatório único; exige Idempotency-Key e saldo disponível.")
    @PostMapping("/admin/deposits/{id}/reversal")
    @ResponseStatus(HttpStatus.CREATED)
    public LedgerService.Receipt reverse(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
        @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Reversal request) {
        return ledger.reverse(UUID.fromString(jwt.getSubject()),id,request.reason(),key);
    }

    @Operation(summary="Consultar saldo", description="CLIENTE. amount é saldo contábil, reserved é reserva antifraude e available é o saldo disponível.")
    @GetMapping("/accounts/me/balance")
    public Balance balance(@AuthenticationPrincipal Jwt jwt) {
        UUID account = myAccount(UUID.fromString(jwt.getSubject()));
        UUID ledgerAccount = jdbc.queryForObject("select ledger_account_id from customer_accounts where id=?",
            (rs,n) -> (UUID)rs.getObject(1),account);
        return jdbc.queryForObject("""
            select book,held,book-held as available from (
              select (select coalesce(sum(case when side='CREDIT' then amount else -amount end),0)
                      from ledger_postings where ledger_account_id=?) as book,
                     (select coalesce(sum(amount),0) from fraud_cases
                      where source_account_id=? and status='PENDING') as held
            ) snapshot
            """,(rs,n)->new Balance(account,rs.getBigDecimal("book").setScale(2).toPlainString(),
                rs.getBigDecimal("held").setScale(2).toPlainString(),rs.getBigDecimal("available").setScale(2).toPlainString()),ledgerAccount,account);
    }

    @Operation(summary="Consultar extrato", description="CLIENTE. Paginação: page >= 0; size entre 1 e 100.")
    @GetMapping("/accounts/me/statement")
    public List<Entry> statement(@AuthenticationPrincipal Jwt jwt,
        @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="20") int size) {
        if (page < 0 || size < 1 || size > 100 || (long)page * size > Integer.MAX_VALUE)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Paginação inválida");
        UUID account = myAccount(UUID.fromString(jwt.getSubject()));
        return jdbc.query("""
            select o.id,o.kind,p.side,p.amount,p.created_at
            from ledger_postings p join ledger_operations o on o.id=p.operation_id
            join customer_accounts a on a.ledger_account_id=p.ledger_account_id
            where a.id=? order by p.created_at desc,p.id desc limit ? offset ?
            """,(rs,n) -> new Entry((UUID)rs.getObject(1),rs.getString(2),rs.getString(3),
                rs.getBigDecimal(4).toPlainString(),rs.getTimestamp(5).toInstant()),
            account,size,page*size);
    }

    @Operation(summary="Consultar operação", description="CLIENTE participante da operação; GERENTE e AUDITOR possuem acesso ampliado.")
    @GetMapping("/operations/{id}")
    public LedgerService.Receipt receipt(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID actor = UUID.fromString(jwt.getSubject());
        String role = jwt.getClaimAsString("role");
        boolean privileged = "GERENTE".equals(role) || "AUDITOR".equals(role);
        Integer visible = jdbc.queryForObject("""
            select count(*) from ledger_operations o
            join customer_accounts a on a.id=o.account_id
            left join customer_accounts b on b.id=o.destination_account_id
            where o.id=? and (? or a.owner_id=? or b.owner_id=?)
            """, Integer.class,id,privileged,actor,actor);
        if (visible==null || visible==0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Operação não encontrada");
        return ledger.receipt(id);
    }

    private UUID myAccount(UUID user) {
        var rows = jdbc.query("select id from customer_accounts where owner_id=? and status <> 'CLOSED'",
            (rs,n) -> (UUID)rs.getObject(1),user);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada");
        return rows.getFirst();
    }

    public record Deposit(@NotNull UUID accountId,@NotBlank @Schema(description="Valor monetário positivo em string decimal, com até duas casas", example="10.00") String amount,@NotBlank String reason) {}
    public record Reversal(@NotBlank String reason) {}
    public record Balance(UUID accountId,@Schema(description="Saldo contábil em string decimal", example="10.00") String amount,String reserved,String available) {}
    public record Entry(UUID operationId,String kind,String side,@Schema(description="Valor monetário positivo em string decimal, com até duas casas", example="10.00") String amount,Instant createdAt) {}
}
