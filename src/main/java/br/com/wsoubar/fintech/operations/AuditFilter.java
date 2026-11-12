package br.com.wsoubar.fintech.operations;

import java.io.IOException;
import java.util.UUID;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

public class AuditFilter extends OncePerRequestFilter {
    private final AuditWriter audit;
    private final MeterRegistry metrics;
    public AuditFilter(AuditWriter audit,MeterRegistry metrics) { this.audit=audit; this.metrics=metrics; }
    @Override protected boolean shouldNotFilter(HttpServletRequest req) { return !req.getRequestURI().startsWith("/api/"); }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)
        throws ServletException,IOException {
        UUID correlation;
        try { correlation=UUID.fromString(req.getHeader("X-Correlation-ID")); }
        catch(RuntimeException ex) { correlation=UUID.randomUUID(); }
        AuditContext.set(correlation);
        res.setHeader("X-Correlation-ID",correlation.toString());
        boolean failed=false;
        try { chain.doFilter(req,res); }
        catch(ServletException | IOException | RuntimeException ex) { failed=true; throw ex; }
        finally {
            var auth=SecurityContextHolder.getContext().getAuthentication();
            UUID actor=null;
            if(auth!=null && auth.getPrincipal() instanceof Jwt jwt) {
                try { actor=UUID.fromString(jwt.getSubject()); }
                catch(IllegalArgumentException ex) { /* Token externo sem identificador local. */ }
            }
            Object matched=req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            // Rotas não resolvidas/autorização negada não copiam o caminho arbitrário recebido.
            String route=matched==null ? "UNMATCHED" : matched.toString();
            try { audit.http(actor,req.getMethod(),route,failed ? 500 : res.getStatus(),correlation); }
            catch(RuntimeException ex) { metrics.counter("fintech.audit.write.failures").increment(); }
            finally { AuditContext.clear(); }
        }
    }
}
