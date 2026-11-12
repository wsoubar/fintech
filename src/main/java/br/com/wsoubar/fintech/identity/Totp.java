package br.com.wsoubar.fintech.identity;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class Totp {
    private Totp() {}

    static String code(byte[] secret,long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret,"HmacSHA1"));
            byte[] digest = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
            int offset = digest[digest.length-1] & 15;
            int number = ByteBuffer.wrap(digest,offset,4).getInt() & Integer.MAX_VALUE;
            return String.format(Locale.ROOT,"%06d",number % 1_000_000);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("TOTP indisponível",ex);
        }
    }

    static String base32(byte[] secret) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        StringBuilder result = new StringBuilder();
        int buffer=0, bits=0;
        for (byte value : secret) {
            buffer=(buffer<<8)|(value&255);
            bits+=8;
            while(bits>=5) {
                bits-=5;
                result.append(alphabet.charAt((buffer>>bits)&31));
            }
        }
        if(bits>0) result.append(alphabet.charAt((buffer<<(5-bits))&31));
        return result.toString();
    }
}
