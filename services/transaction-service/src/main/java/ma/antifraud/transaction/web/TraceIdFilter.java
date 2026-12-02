package ma.antifraud.transaction.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {
    private static final String INSTANCE = System.getenv().getOrDefault("HOSTNAME", "transaction-service");
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader("X-Trace-Id");
        String trace = incoming != null && incoming.matches("[A-Za-z0-9_-]{1,64}") ? incoming : UUID.randomUUID().toString();
        String previous = MDC.get("traceId");
        MDC.put("traceId", trace);
        request.setAttribute("traceId", trace);
        response.setHeader("X-Trace-Id", trace);
        response.setHeader("X-Served-By", INSTANCE);
        try { chain.doFilter(request, response); }
        finally { if (previous == null) MDC.remove("traceId"); else MDC.put("traceId", previous); }
    }
}
