package br.com.wsoubar.fintech.identity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.encrypt.Encryptors;

class MfaEncryptionTest {
    @Test
    @SuppressWarnings("deprecation") // Verifica interoperabilidade com a API usada nos dados já persistidos.
    void preservesExistingTotpSecretsAndAuthenticatedEncryption() {
        String key = "YWJjZGVmMDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODk=";
        var legacy = Encryptors.stronger(key, "2c7b1d95a1b8b3ea31ecaf2ca1c8c9bc");
        var current = MfaService.compatibleEncryptor(key);
        byte[] secret = "totp-fixture-secret".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(secret, current.decrypt(legacy.encrypt(secret)));
        byte[] encrypted = current.encrypt(secret);
        assertArrayEquals(secret, legacy.decrypt(encrypted));
        encrypted[encrypted.length - 1] ^= 1;
        assertThrows(IllegalStateException.class, () -> current.decrypt(encrypted));
    }
}
