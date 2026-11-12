package br.com.wsoubar.fintech.fraud;

import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AttemptCounter {
    private final StringRedisTemplate redis;
    private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>("""
        local count = redis.call('INCR', KEYS[1])
        if count == 1 then redis.call('EXPIRE', KEYS[1], 60) end
        return count
        """, Long.class);
    public AttemptCounter(StringRedisTemplate redis) { this.redis=redis; }
    public long increment(UUID actor) {
        try {
            Long result=redis.execute(COUNT,List.of("fraud:attempts:"+actor));
            if(result==null) throw new IllegalStateException("Contador indisponível");
            return result;
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Antifraude indisponível; tente novamente com a mesma Idempotency-Key");
        }
    }
}
