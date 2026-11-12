package br.com.wsoubar.fintech.identity;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

@Tag(name="Autenticação")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService service;
    public AuthController(AuthService service) { this.service = service; }

    @Operation(summary="Cadastrar cliente", description="Público. Cria usuário CLIENTE; não abre conta automaticamente.")
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public Registered register(@Valid @RequestBody Register request) {
        return new Registered(service.register(request.login(), request.password()));
    }

    @Operation(summary="Autenticar usuário", description="Público. Use factor quando TOTP estiver habilitado. Retorna access token JWT e refresh token.")
    @PostMapping("/login")
    public AuthService.Tokens login(@Valid @RequestBody Login request) {
        return service.login(request.login(), request.password(), request.factor());
    }

    @Operation(summary="Renovar tokens", description="Público. Rotaciona o refresh token; reutilização revoga a família.")
    @PostMapping("/refresh")
    public AuthService.Tokens refresh(@Valid @RequestBody Refresh request) {
        var tokens = service.refresh(request.refreshToken());
        if (tokens == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Refresh token inválido");
        return tokens;
    }

    @Operation(summary="Encerrar sessão", description="Qualquer usuário autenticado. Revoga o refresh token informado.")
    @SecurityRequirement(name="bearerAuth")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Refresh request) {
        service.logout(UUID.fromString(jwt.getSubject()), request.refreshToken());
    }

    public record Register(@NotBlank @Email String login, @NotBlank @Size(min=12,max=128) String password) {}
    public record Login(@NotBlank @Size(max=160) String login, @NotBlank @Size(max=128) String password,
                        @Size(max=22) String factor) {}
    public record Refresh(@NotBlank String refreshToken) {}
    public record Registered(UUID id) {}
}
