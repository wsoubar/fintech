package br.com.wsoubar.fintech.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final MfaService mfa;
    private final SecureRandom random = new SecureRandom();

    public AuthService(JdbcTemplate jdbc, PasswordEncoder passwords, JwtEncoder encoder, MfaService mfa) {
        this.jdbc = jdbc; this.passwords = passwords; this.encoder = encoder; this.mfa = mfa;
    }

    @Transactional
    public UUID register(String login, String password) {
        UUID id = UUID.randomUUID();
        br.com.wsoubar.fintech.operations.AuditContext.database(jdbc,id);
        try {
            jdbc.update("insert into app_users(id,login,password_hash,role,status) values (?,?,?,?,?)",
                id, login.toLowerCase(java.util.Locale.ROOT), passwords.encode(password), "CLIENTE", "ACTIVE");
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Login já cadastrado");
        }
        return id;
    }

    @Transactional(noRollbackFor=ResponseStatusException.class)
    public Tokens login(String login, String password, String factor) {
        var users = jdbc.query("select id,password_hash,role from app_users where login=? and status='ACTIVE' for update",
            (rs, n) -> new User(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3)),
            login.toLowerCase(java.util.Locale.ROOT));
        // Verificar um hash mesmo para usuário ausente reduz a diferença de tempo.
        String hash = users.isEmpty() ? "$2a$10$7EqJtq98hPqEX7fNZaFWoOHiEwh00BRWCZpsFrP5As5CcJtX2k7ma" : users.getFirst().hash();
        User user=users.isEmpty() ? null : users.getFirst();
        if(user!=null) mfa.checkThrottle(user.id());
        if(!passwords.matches(password,hash) || user==null || !mfa.verify(user.id(),factor)) {
            if(user!=null) mfa.failedAttempt(user.id());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Credenciais inválidas");
        }
        mfa.resetAttempts(user.id());
        return issue(user,UUID.randomUUID());
    }

    @Transactional
    public Tokens refresh(String raw) {
        String digest = hash(raw);
        var owners=jdbc.query("select user_id from refresh_tokens where token_hash=?",
            (rs,n) -> rs.getObject(1,UUID.class),digest);
        if(owners.isEmpty()) return null;
        lockUser(owners.getFirst());
        var rows = jdbc.query("select id,user_id,family_id,expires_at,consumed_at,revoked_at from refresh_tokens where token_hash=? for update",
            (rs, n) -> new Session(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2)),
                UUID.fromString(rs.getString(3)), rs.getTimestamp(4).toInstant(),
                rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant()), digest);
        if (rows.isEmpty()) return null;
        Session session = rows.getFirst();
        if (session.consumed() != null) {
            jdbc.update("update refresh_tokens set revoked_at=now() where family_id=? and revoked_at is null", session.family());
            return null; // A revogação precisa ser commitada; o controller responde 401.
        }
        if (session.revoked() != null || session.expires().isBefore(Instant.now())) return null;
        var users = jdbc.query("select role from app_users where id=? and status='ACTIVE'",
            (rs, n) -> rs.getString(1), session.user());
        if (users.isEmpty()) return null;
        jdbc.update("update refresh_tokens set consumed_at=now() where id=?", session.id());
        return issue(new User(session.user(), "", users.getFirst()), session.family());
    }

    @Transactional
    public void logout(UUID user, String raw) {
        lockUser(user);
        jdbc.update("update refresh_tokens set revoked_at=now() where family_id in "
            + "(select family_id from refresh_tokens where token_hash=? and user_id=?) and revoked_at is null",
            hash(raw), user);
    }

    private void lockUser(UUID id) {
        jdbc.queryForObject("select id from app_users where id=? for update",UUID.class,id);
    }

    private Tokens issue(User user, UUID family) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("fintech").subject(user.id().toString())
            .issuedAt(now).expiresAt(now.plus(10, ChronoUnit.MINUTES))
            .claim("role", user.role()).build();
        String access = encoder.encode(JwtEncoderParameters.from(
            JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("insert into refresh_tokens(id,user_id,family_id,token_hash,expires_at) values (?,?,?,?,?)",
            UUID.randomUUID(), user.id(), family, hash(refresh),
            java.sql.Timestamp.from(now.plus(7, ChronoUnit.DAYS)));
        return new Tokens(access, refresh, 600);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private record User(UUID id, String hash, String role) {}
    private record Session(UUID id, UUID user, UUID family, Instant expires, Instant consumed, Instant revoked) {}
    public record Tokens(String accessToken, String refreshToken, long expiresInSeconds) {}
}
