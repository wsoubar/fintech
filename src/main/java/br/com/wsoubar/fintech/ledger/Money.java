package br.com.wsoubar.fintech.ledger;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record Money(BigDecimal amount) {
    public Money {
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
            || amount.precision() - amount.scale() > 17)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Valor inválido");
        amount = amount.setScale(2, RoundingMode.UNNECESSARY);
    }

    public static Money parse(String value) {
        try { return new Money(new BigDecimal(value)); }
        catch (NumberFormatException | NullPointerException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Valor inválido");
        }
    }
}
