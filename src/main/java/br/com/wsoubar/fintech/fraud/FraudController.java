package br.com.wsoubar.fintech.fraud;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import br.com.wsoubar.fintech.transfers.TransferService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Tag(name="Antifraude")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1/admin/fraud-cases")
public class FraudController {
    private final JdbcTemplate jdbc;
    private final TransferService transfers;
    public FraudController(JdbcTemplate jdbc,TransferService transfers) { this.jdbc=jdbc; this.transfers=transfers; }
    @Operation(summary="Listar casos antifraude", description="GERENTE ativo e habilitado em fraud_reviewers. Até 100 casos mais recentes.")
    @GetMapping
    public List<Map<String,Object>> list(@AuthenticationPrincipal Jwt jwt) {
        UUID actor=UUID.fromString(jwt.getSubject());
        if(!Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists(select 1 from fraud_reviewers r join app_users u on u.id=r.user_id
            where u.id=? and u.role='GERENTE' and u.status='ACTIVE')
            """,Boolean.class,actor))) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Permissão de análise de fraude exigida");
        return jdbc.queryForList("""
            select id,source_account_id,destination_account_id,cast(amount as text) as amount,rules,status,created_at,expires_at,
                   operation_id,decided_by,decided_at,decision_reason
            from fraud_cases order by created_at desc,id desc limit 100
            """);
    }
    @Operation(summary="Decidir caso antifraude", description="GERENTE ativo e habilitado em fraud_reviewers. Aprovação liquida uma única vez, revalidando saldo e limites; rejeição ou expiração libera a reserva. Repetição retorna a decisão existente.")
    @PostMapping("/{id}/decision")
    public TransferService.Receipt decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@Valid @RequestBody Decision body) {
        return transfers.decideFraud(id,UUID.fromString(jwt.getSubject()),body.approve(),body.reason());
    }
    @Schema(name="FraudControllerDecision")
    public record Decision(@NotNull Boolean approve,@NotBlank @Size(max=500) String reason) {}
}
