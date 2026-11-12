package br.com.wsoubar.fintech.scheduling;

import br.com.wsoubar.fintech.ledger.Money;
import br.com.wsoubar.fintech.transfers.PixKey;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/schedules")
public class ScheduleController {
    private final ScheduleService service;
    public ScheduleController(ScheduleService service) {this.service=service;}
    public record Request(@NotBlank String destinationKey, @NotBlank @Size(max=64) String amount,
                          @Size(max=500) String description, @NotNull OffsetDateTime dueAt) {}
    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public ScheduleService.View create(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Request body) {
        return service.create(UUID.fromString(jwt.getSubject()),PixKey.parse(body.destinationKey()),
            Money.parse(body.amount()),body.description(),body.dueAt().toInstant());
    }
    @GetMapping public List<ScheduleService.View> list(@AuthenticationPrincipal Jwt jwt) {
        return service.list(UUID.fromString(jwt.getSubject()));
    }
    @GetMapping("/{id}") public ScheduleService.View get(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return service.get(UUID.fromString(jwt.getSubject()),id);
    }
    @PostMapping("/{id}/cancel") public ScheduleService.View cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return service.cancel(UUID.fromString(jwt.getSubject()),id);
    }
}
