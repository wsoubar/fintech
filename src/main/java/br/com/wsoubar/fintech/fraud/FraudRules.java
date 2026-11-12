package br.com.wsoubar.fintech.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;

public final class FraudRules {
    private FraudRules() {}
    public static String evaluate(BigDecimal amount, BigDecimal average, int history,
                                  boolean knownRecipient, long attempts, Instant now) {
        var reasons=new ArrayList<String>();
        if(amount.compareTo(new BigDecimal("5000.00"))>=0 ||
            (history>=3 && amount.compareTo(new BigDecimal("500.00"))>=0 &&
             amount.compareTo(average.multiply(new BigDecimal("3")))>=0)) reasons.add("ATYPICAL_AMOUNT");
        if(attempts>=6) reasons.add("ATTEMPT_VOLUME");
        int hour=now.atZone(ZoneId.of("America/Sao_Paulo")).getHour();
        if(hour<6 && amount.compareTo(new BigDecimal("500.00"))>=0) reasons.add("UNUSUAL_HOUR");
        if(!knownRecipient && amount.compareTo(new BigDecimal("2000.00"))>=0) reasons.add("NEW_RECIPIENT_HIGH_AMOUNT");
        return String.join(",",reasons);
    }
}
