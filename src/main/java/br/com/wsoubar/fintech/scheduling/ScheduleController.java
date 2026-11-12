package br.com.wsoubar.fintech.scheduling;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import br.com.wsoubar.fintech.ledger.Money;
import br.com.wsoubar.fintech.transfers.PixKey;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@Tag(name="Agendamentos")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1/schedules")
public class ScheduleController {
    private final ScheduleService service;
    public ScheduleController(ScheduleService service) {this.service=service;}
    @Schema(name="ScheduleControllerRequest")
    public record Request(@NotBlank String destinationKey, @NotBlank @Size(max=64) @Schema(description="Valor monetário positivo em string decimal, com até duas casas", example="10.00") String amount,
                          @Size(max=500) String description, @NotNull OffsetDateTime dueAt) {}
    @Operation(summary="Agendar transferência", description="CLIENTE. dueAt deve ser futuro e incluir fuso. Não exige Idempotency-Key; cada criação gera um agendamento e uma chave interna de execução. Não reserva saldo na criação.")
    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public ScheduleService.View create(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Request body) {
        return service.create(UUID.fromString(jwt.getSubject()),PixKey.parse(body.destinationKey()),
            Money.parse(body.amount()),body.description(),body.dueAt().toInstant());
    }
    @Operation(summary="Listar meus agendamentos", description="CLIENTE. Estados: PENDING, REVIEW, COMPLETED, FAILED e CANCELLED.")
    @GetMapping public List<ScheduleService.View> list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(UUID.fromString(jwt.getSubject()));
    }
    @Operation(summary="Consultar agendamento", description="CLIENTE. Apenas agendamentos próprios.")
    @GetMapping("/{id}") public ScheduleService.View get(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return service.get(UUID.fromString(jwt.getSubject()),id);
    }
    @Operation(summary="Cancelar agendamento", description="CLIENTE titular. Cancela PENDING; repetição em CANCELLED é aceita. Execução decidida ou REVIEW retorna 409.")
    @PostMapping("/{id}/cancel") public ScheduleService.View cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return service.cancel(UUID.fromString(jwt.getSubject()),id);
    }
}
