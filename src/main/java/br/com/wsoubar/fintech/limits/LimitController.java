package br.com.wsoubar.fintech.limits;

import br.com.wsoubar.fintech.ledger.Money;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class LimitController {
    private final LimitService limits;
    public LimitController(LimitService limits) { this.limits = limits; }

    @PostMapping("/accounts/me/limit-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public LimitService.Request create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Increase body) {
        return limits.create(UUID.fromString(jwt.getSubject()),Money.parse(body.perOperation()),Money.parse(body.daily()));
    }

    @GetMapping("/accounts/me/limit-requests")
    public List<LimitService.Request> mine(@AuthenticationPrincipal Jwt jwt) {
        return limits.list(UUID.fromString(jwt.getSubject()));
    }

    @GetMapping("/admin/limit-requests")
    public List<LimitService.Request> all() { return limits.list(null); }

    @PostMapping("/admin/limit-requests/{id}/decision")
    public LimitService.Request decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,
                                       @Valid @RequestBody Decision body) {
        return limits.decide(id,UUID.fromString(jwt.getSubject()),body.approve(),body.reason());
    }

    public record Increase(@NotBlank @Size(max=64) String perOperation,@NotBlank @Size(max=64) String daily) {}
    public record Decision(@NotNull Boolean approve,@NotBlank @Size(max=500) String reason) {}
}
