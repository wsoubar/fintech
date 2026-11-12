package br.com.wsoubar.fintech.accounts;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Tag(name="Contas")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {
    private final JdbcTemplate jdbc;
    public AccountController(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Operation(summary="Abrir conta", description="CLIENTE. Uma conta ativa por titular.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Account open(@AuthenticationPrincipal Jwt jwt) {
        UUID user = UUID.fromString(jwt.getSubject());
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,user);
        UUID ledger = UUID.randomUUID(), account = UUID.randomUUID();
        jdbc.update("insert into ledger_accounts(id,kind) values (?,?)", ledger, "CUSTOMER_LIABILITY");
        try {
            jdbc.update("insert into customer_accounts(id,owner_id,ledger_account_id,status) values (?,?,?,?)",
                account, user, ledger, "ACTIVE");
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Conta já aberta");
        }
        return new Account(account, "ACTIVE");
    }

    @Operation(summary="Consultar minha conta", description="CLIENTE. Retorna a conta do usuário autenticado.")
    @GetMapping("/me")
    public Account me(@AuthenticationPrincipal Jwt jwt) {
        var accounts = jdbc.query("select id,status from customer_accounts where owner_id=? and status <> 'CLOSED'",
            (rs,n) -> new Account(UUID.fromString(rs.getString(1)), rs.getString(2)),
            UUID.fromString(jwt.getSubject()));
        if (accounts.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada");
        return accounts.getFirst();
    }

    @Operation(summary="Consultar conta por ID", description="CLIENTE consulta apenas a própria conta; GERENTE e AUDITOR podem consultar outras.")
    @GetMapping("/{id}")
    public Account byId(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID subject = UUID.fromString(jwt.getSubject());
        String role = jwt.getClaimAsString("role");
        var accounts = jdbc.query("select id,status,owner_id from customer_accounts where id=?",
            (rs,n) -> new AccountOwner(UUID.fromString(rs.getString(1)), rs.getString(2),
                UUID.fromString(rs.getString(3))), id);
        if (accounts.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada");
        var account = accounts.getFirst();
        if ("CLIENTE".equals(role) && !account.owner().equals(subject))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta não encontrada");
        return new Account(account.id(), account.status());
    }

    private record AccountOwner(UUID id, String status, UUID owner) {}
    public record Account(UUID id, String status) {}
}
