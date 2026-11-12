package br.com.wsoubar.fintech.identity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.security.crypto.encrypt.AesGcmBytesEncryptor;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MfaService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final BytesEncryptor encryption;
    private final SecureRandom random = new SecureRandom();

    public MfaService(JdbcTemplate jdbc, PasswordEncoder passwords,
                      @Value("${app.mfa.secret-base64}") String key) {
        this.jdbc=jdbc;
        this.passwords=passwords;
        if (Base64.getDecoder().decode(key).length<32)
            throw new IllegalArgumentException("APP_MFA_SECRET_BASE64 precisa de pelo menos 32 bytes");
        encryption=compatibleEncryptor(key);
    }

    static BytesEncryptor compatibleEncryptor(String key) {
        // Preserva a derivação dos segredos TOTP existentes; withPassword usa outra KDF.
        try {
            var spec = new PBEKeySpec(key.toCharArray(),
                HexFormat.of().parseHex("2c7b1d95a1b8b3ea31ecaf2ca1c8c9bc"), 1024, 256);
            try {
                return AesGcmBytesEncryptor.withSecretKey(
                    SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec)).build();
            } finally {
                spec.clearPassword();
            }
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Não foi possível configurar a criptografia TOTP", ex);
        }
    }

    public record Setup(String secret, String uri) {}
    public record Recovery(List<String> recoveryCodes) {}
    private record State(String login,String password,String secret,String pending,Instant expires) {}

    @Transactional(noRollbackFor=ResponseStatusException.class)
    public Setup start(UUID user,String password,String factor) {
        State state = lock(user);
        checkThrottle(user);
        if (!passwords.matches(password,state.password()) ||
            (state.secret()!=null && !verify(user,factor))) {
            failedAttempt(user);
            throw unauthorized();
        }
        resetAttempts(user);
        byte[] secret=new byte[20];
        random.nextBytes(secret);
        String encrypted=Base64.getEncoder().encodeToString(encryption.encrypt(secret));
        jdbc.update("""
            update app_users set totp_pending=?,totp_pending_until=clock_timestamp()+interval '10 minutes'
            where id=?
            """,encrypted,user);
        String encoded=Totp.base32(secret);
        return new Setup(encoded,"otpauth://totp/Fintech:"+URLEncoder.encode(state.login(),StandardCharsets.UTF_8)
            +"?secret="+encoded+"&issuer=Fintech&digits=6&period=30");
    }

    @Transactional(noRollbackFor=ResponseStatusException.class)
    public Recovery confirm(UUID user,String code) {
        State state=lock(user);
        checkThrottle(user);
        if (state.pending()==null || state.expires()==null || !state.expires().isAfter(Instant.now()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Configuração TOTP ausente ou expirada");
        Long step=validStep(state.pending(),code,null);
        if (step==null) {
            failedAttempt(user);
            throw unauthorized();
        }
        jdbc.update("""
            update app_users set totp_secret=totp_pending,totp_pending=null,totp_pending_until=null,totp_last_step=?
            where id=?
            """,step,user);
        resetAttempts(user);
        jdbc.update("delete from mfa_recovery_codes where user_id=?",user);
        jdbc.update("update refresh_tokens set revoked_at=now() where user_id=? and revoked_at is null",user);
        List<String> codes=new ArrayList<>();
        for(int i=0;i<8;i++) {
            byte[] raw=new byte[16];
            random.nextBytes(raw);
            String recovery=Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            jdbc.update("insert into mfa_recovery_codes(user_id,code_hash) values (?,?)",user,hash(recovery));
            codes.add(recovery);
        }
        return new Recovery(List.copyOf(codes));
    }

    // O chamador já possui o lock do usuário. O consumo ocorre na mesma transação do login.
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean verify(UUID user,String factor) {
        var state=jdbc.queryForObject("select totp_secret,totp_last_step from app_users where id=?",
            (rs,n) -> new Factor(rs.getString(1),rs.getObject(2,Long.class)),user);
        if (state.secret()==null) return true;
        if (factor==null) return false;
        if (factor.matches("[A-Za-z0-9_-]{22}"))
            return jdbc.update("delete from mfa_recovery_codes where user_id=? and code_hash=?",user,hash(factor))==1;
        Long step=validStep(state.secret(),factor,state.lastStep());
        if (step==null) return false;
        jdbc.update("update app_users set totp_last_step=? where id=?",step,user);
        return true;
    }
    private record Factor(String secret,Long lastStep) {}

    void checkThrottle(UUID user) {
        Boolean blocked=jdbc.queryForObject("""
            select login_failures>=5 and coalesce(login_window>clock_timestamp()-interval '15 minutes',false)
            from app_users where id=?
            """,Boolean.class,user);
        if(Boolean.TRUE.equals(blocked))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Tente novamente em alguns minutos");
    }

    void failedAttempt(UUID user) {
        jdbc.update("""
            update app_users set
                login_failures=case when login_window>clock_timestamp()-interval '15 minutes' then login_failures+1 else 1 end,
                login_window=case when login_window>clock_timestamp()-interval '15 minutes' then login_window else clock_timestamp() end
            where id=?
            """,user);
    }

    void resetAttempts(UUID user) {
        jdbc.update("update app_users set login_failures=0,login_window=null where id=?",user);
    }

    private State lock(UUID user) {
        var rows=jdbc.query("""
            select login,password_hash,totp_secret,totp_pending,totp_pending_until
            from app_users where id=? and status='ACTIVE' for update
            """,(rs,n) -> {
                var expires=rs.getTimestamp(5);
                return new State(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),
                    expires==null ? null : expires.toInstant());
            },user);
        if(rows.isEmpty()) throw unauthorized();
        return rows.getFirst();
    }

    private Long validStep(String ciphertext,String code,Long used) {
        if(code==null || !code.matches("[0-9]{6}")) return null;
        byte[] secret=encryption.decrypt(Base64.getDecoder().decode(ciphertext));
        long current=Instant.now().getEpochSecond()/30;
        for(long step=current+1;step>=current-1;step--) {
            if((used==null || step>used) && MessageDigest.isEqual(
                Totp.code(secret,step).getBytes(StandardCharsets.US_ASCII),code.getBytes(StandardCharsets.US_ASCII)))
                return step;
        }
        return null;
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(code.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Credenciais inválidas");
    }
}
