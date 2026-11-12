package br.com.wsoubar.fintech.transfers;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record PixKey(UUID value) {
    public static PixKey parse(String input) {
        try {
            UUID value = UUID.fromString(input);
            if (!value.toString().equalsIgnoreCase(input)) throw new IllegalArgumentException();
            return new PixKey(value);
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chave Pix interna inválida");
        }
    }
}
