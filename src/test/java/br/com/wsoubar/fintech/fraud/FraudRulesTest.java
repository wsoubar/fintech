package br.com.wsoubar.fintech.fraud;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class FraudRulesTest {
    String rules(String amount,String average,int history,boolean known,long attempts,String time) {
        return FraudRules.evaluate(new BigDecimal(amount),new BigDecimal(average),history,known,attempts,Instant.parse(time));
    }
    static final String NOON="2026-11-12T15:00:00Z";
    @Test void absoluteAndRelativeAmountThresholds() {
        assertThat(rules("4999.99","0",0,true,1,NOON)).isEmpty();
        assertThat(rules("5000","0",0,true,1,NOON)).isEqualTo("ATYPICAL_AMOUNT");
        assertThat(rules("599.99","200",3,true,1,NOON)).isEmpty();
        assertThat(rules("600","200",3,true,1,NOON)).isEqualTo("ATYPICAL_AMOUNT");
        assertThat(rules("600","200",2,true,1,NOON)).isEmpty();
        assertThat(rules("499.99","10",3,true,1,NOON)).isEmpty();
    }
    @Test void newRecipientAndVolumeThresholds() {
        assertThat(rules("1999.99","0",0,false,5,NOON)).isEmpty();
        assertThat(rules("2000","0",0,false,5,NOON)).isEqualTo("NEW_RECIPIENT_HIGH_AMOUNT");
        assertThat(rules("2000","0",0,true,5,NOON)).isEmpty();
        assertThat(rules("1","0",0,true,6,NOON)).isEqualTo("ATTEMPT_VOLUME");
    }
    @Test void unusualHoursUseBusinessZoneAndInclusiveAmount() {
        assertThat(rules("500","0",0,true,1,"2026-11-12T02:59:59Z")).isEmpty();
        assertThat(rules("500","0",0,true,1,"2026-11-12T03:00:00Z")).isEqualTo("UNUSUAL_HOUR");
        assertThat(rules("499.99","0",0,true,1,"2026-11-12T08:59:59Z")).isEmpty();
        assertThat(rules("500","0",0,true,1,"2026-11-12T08:59:59Z")).isEqualTo("UNUSUAL_HOUR");
        assertThat(rules("500","0",0,true,1,"2026-11-12T09:00:00Z")).isEmpty();
    }
}
