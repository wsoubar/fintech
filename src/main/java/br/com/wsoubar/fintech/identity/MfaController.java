package br.com.wsoubar.fintech.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/totp")
public class MfaController {
    private final MfaService mfa;
    public MfaController(MfaService mfa) { this.mfa=mfa; }

    @PostMapping("/start")
    public ResponseEntity<MfaService.Setup> start(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Start body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(mfa.start(UUID.fromString(jwt.getSubject()),body.password(),body.factor()));
    }

    @PostMapping("/confirm")
    public ResponseEntity<MfaService.Recovery> confirm(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Confirm body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(mfa.confirm(UUID.fromString(jwt.getSubject()),body.code()));
    }

    public record Start(@NotBlank @Size(max=128) String password,@Size(max=22) String factor) {}
    public record Confirm(@NotNull @Pattern(regexp="[0-9]{6}") String code) {}
}
