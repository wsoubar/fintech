package br.com.wsoubar.fintech.security;

import java.util.Base64;
import jakarta.servlet.DispatcherType;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

@Configuration
public class SecurityConfig {
    @Bean
    SecretKey jwtKey(@Value("${app.jwt.secret-base64}") String encoded) {
        byte[] key = Base64.getDecoder().decode(encoded);
        if (key.length < 32) throw new IllegalArgumentException("JWT key must contain at least 32 bytes");
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean JwtEncoder jwtEncoder(SecretKey key) { return new NimbusJwtEncoder(new ImmutableSecret<>(key)); }
    @Bean JwtDecoder jwtDecoder(SecretKey key) { return NimbusJwtDecoder.withSecretKey(key).build(); }
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, br.com.wsoubar.fintech.operations.AuditWriter audit, io.micrometer.core.instrument.MeterRegistry metrics, @Value("${management.server.port:0}") int managementPort, org.springframework.core.env.Environment environment) throws Exception {
        JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("role");
        roles.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return http.csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/**").permitAll()
                .requestMatchers("/readyz", "/livez", "/actuator/health", "/actuator/health/readiness", "/actuator/health/liveness", "/actuator/info").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/logout", "/api/v1/auth/totp/start", "/api/v1/auth/totp/confirm").authenticated()
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/audit-events").hasRole("AUDITOR")
                .requestMatchers("/actuator/prometheus").access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(isManagementPort(context.getRequest().getLocalPort(),managementPort,environment)))
                .requestMatchers("/api/v1/admin/fraud-cases", "/api/v1/admin/fraud-cases/**").hasRole("GERENTE")
                .requestMatchers("/api/v1/accounts/me/limit-requests").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/admin/limit-requests").hasAnyRole("GERENTE", "AUDITOR")
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/limit-requests/*/decision").hasRole("GERENTE")
                .requestMatchers(HttpMethod.POST, "/api/v1/admin/simulated-deposits", "/api/v1/admin/deposits/*/reversal").hasRole("GERENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/operations/*").hasAnyRole("CLIENTE", "GERENTE", "AUDITOR")
                .requestMatchers(HttpMethod.GET, "/api/v1/accounts/me/balance", "/api/v1/accounts/me/statement").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.POST, "/api/v1/pix-keys", "/api/v1/transfers").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/pix-keys/**").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/transfers/*").hasAnyRole("CLIENTE", "GERENTE", "AUDITOR")
                .requestMatchers(HttpMethod.POST, "/api/v1/accounts").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/accounts/me").hasRole("CLIENTE")
                .requestMatchers(HttpMethod.GET, "/api/v1/accounts/*").hasAnyRole("CLIENTE", "GERENTE", "AUDITOR")
                .requestMatchers("/api/v1/schedules", "/api/v1/schedules/**").hasRole("CLIENTE")
                .anyRequest().denyAll())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((req, res, ex) -> {
                    res.setStatus(401);
                    res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    res.getWriter().write("{\"title\":\"Não autenticado\",\"status\":401}");
                })
                .accessDeniedHandler((req, res, ex) -> {
                    res.setStatus(403);
                    res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    res.getWriter().write("{\"title\":\"Acesso negado\",\"status\":403}");
                }))
            .addFilterBefore(new br.com.wsoubar.fintech.operations.AuditFilter(audit,metrics), org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
            .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
            .build();
    }
    private static boolean isManagementPort(int port,int configured,org.springframework.core.env.Environment env) {
        int management=env.getProperty("local.management.port",Integer.class,configured);
        int api=env.getProperty("local.server.port",Integer.class,env.getProperty("server.port",Integer.class,8080));
        return management>0 && management!=api && port==management;
    }

}
