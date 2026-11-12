package br.com.wsoubar.fintech.transfers;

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

@RestController
@RequestMapping("/api/v1")
public class TransferController {
    private final PixKeyService keys;
    private final TransferService transfers;
    public TransferController(PixKeyService keys, TransferService transfers) {
        this.keys=keys; this.transfers=transfers;
    }

    @PostMapping("/pix-keys")
    public PixKeyService.KeyView createKey(@AuthenticationPrincipal Jwt jwt) {
        return keys.create(UUID.fromString(jwt.getSubject()));
    }
    @GetMapping("/pix-keys/me")
    public List<PixKeyService.KeyView> myKeys(@AuthenticationPrincipal Jwt jwt) {
        return keys.mine(UUID.fromString(jwt.getSubject()));
    }
    @GetMapping("/pix-keys/{key}")
    public PixKeyService.KeyView resolve(@PathVariable String key) {
        return keys.resolve(PixKey.parse(key));
    }
    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public TransferService.Receipt transfer(@AuthenticationPrincipal Jwt jwt,
        @RequestHeader("Idempotency-Key") UUID requestKey, @Valid @RequestBody TransferRequest request) {
        return transfers.transfer(UUID.fromString(jwt.getSubject()),PixKey.parse(request.destinationKey()),
            Money.parse(request.amount()),request.description(),requestKey);
    }
    @GetMapping("/transfers/{id}")
    public TransferService.Receipt receipt(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        boolean privileged = "GERENTE".equals(jwt.getClaimAsString("role"))
            || "AUDITOR".equals(jwt.getClaimAsString("role"));
        return transfers.visibleReceipt(id,UUID.fromString(jwt.getSubject()),privileged);
    }

    public record TransferRequest(@NotBlank String destinationKey,@NotBlank @Size(max=64) String amount,
                                  @Size(max=500) String description) {}
}
