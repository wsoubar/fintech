package br.com.wsoubar.fintech.transfers;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import br.com.wsoubar.fintech.ledger.Money;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@Tag(name="Pix e transferências")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1")
public class TransferController {
    private final PixKeyService keys;
    private final TransferService transfers;
    public TransferController(PixKeyService keys, TransferService transfers) {
        this.keys=keys; this.transfers=transfers;
    }

    @Operation(summary="Criar chave Pix aleatória", description="CLIENTE. Chave fictícia vinculada à conta ativa.")
    @PostMapping("/pix-keys")
    public PixKeyService.KeyView createKey(@AuthenticationPrincipal Jwt jwt) {
        return keys.create(UUID.fromString(jwt.getSubject()));
    }
    @Operation(summary="Listar minhas chaves Pix", description="CLIENTE. Chaves do titular autenticado.")
    @GetMapping("/pix-keys/me")
    public List<PixKeyService.KeyView> myKeys(@AuthenticationPrincipal Jwt jwt) {
        return keys.mine(UUID.fromString(jwt.getSubject()));
    }
    @Operation(summary="Consultar destinatário Pix", description="CLIENTE. Resolve uma chave Pix ativa.")
    @GetMapping("/pix-keys/{key}")
    public PixKeyService.KeyView resolve(@PathVariable String key) {
        return keys.resolve(PixKey.parse(key));
    }
    @Operation(summary="Transferir valor", description="CLIENTE. Exige Idempotency-Key. Retorna 201 inclusive em replay. status COMPLETED indica liquidação; AWAITING_REVIEW indica reserva de saldo para análise antifraude. Nesse caso id identifica o caso; após aprovação, o recibo passa a identificar a operação liquidada. Kafka indisponível não impede commit: a outbox repete a publicação.")
    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferService.Receipt transfer(@AuthenticationPrincipal Jwt jwt,
        @RequestHeader("Idempotency-Key") UUID requestKey, @Valid @RequestBody TransferRequest request) {
        return transfers.transfer(UUID.fromString(jwt.getSubject()),PixKey.parse(request.destinationKey()),
            Money.parse(request.amount()),request.description(),requestKey);
    }
    @Operation(summary="Consultar transferência ou caso antifraude", description="CLIENTE participante; GERENTE e AUDITOR possuem acesso ampliado.")
    @GetMapping("/transfers/{id}")
    public TransferService.Receipt receipt(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        boolean privileged = "GERENTE".equals(jwt.getClaimAsString("role"))
            || "AUDITOR".equals(jwt.getClaimAsString("role"));
        return transfers.visibleReceipt(id,UUID.fromString(jwt.getSubject()),privileged);
    }

    public record TransferRequest(@NotBlank String destinationKey,@NotBlank @Size(max=64) @Schema(description="Valor monetário positivo em string decimal, com até duas casas", example="10.00") String amount,
                                  @Size(max=500) String description) {}
}
