package br.com.wsoubar.fintech.identity;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@Tag(name="Autenticação multifator")
@SecurityRequirement(name="bearerAuth")
@RestController
@RequestMapping("/api/v1/auth/totp")
public class MfaController {
    private final MfaService mfa;
    public MfaController(MfaService mfa) { this.mfa=mfa; }

    @Operation(summary="Iniciar configuração TOTP", description="Usuário autenticado. Exige senha e, se TOTP já estiver ativo, fator atual. Guarde o segredo com segurança.")
    @PostMapping("/start")
    public ResponseEntity<MfaService.Setup> start(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Start body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(mfa.start(UUID.fromString(jwt.getSubject()),body.password(),body.factor()));
    }

    @Operation(summary="Confirmar configuração TOTP", description="Usuário autenticado. Retorna códigos de recuperação uma única vez e revoga refresh tokens.")
    @PostMapping("/confirm")
    public ResponseEntity<MfaService.Recovery> confirm(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Confirm body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(mfa.confirm(UUID.fromString(jwt.getSubject()),body.code()));
    }

    public record Start(@NotBlank @Size(max=128) String password,@Size(max=22) String factor) {}
    public record Confirm(@NotNull @Pattern(regexp="[0-9]{6}") String code) {}
}
