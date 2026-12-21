package de.dahaem.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Logs one line (logger "timing") for every request that takes at least {@code dahaem.timing.slow-ms} milliseconds:
 * method, path, status and duration. Nothing else is logged: no query string, no header, no user, no body. A value of 0
 * logs every request; a negative value switches the log off. It exists to find out which API call makes a page slow.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class RequestTimingFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger("timing");

    private final long slowMs;

    public RequestTimingFilter(@Value("${dahaem.timing.slow-ms:300}") long slowMs) {
        this.slowMs = slowMs;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (slowMs >= 0 && ms >= slowMs) {
                LOG.info("{} {} -> {} in {} ms", request.getMethod(), request.getRequestURI(), response.getStatus(), ms);
            }
        }
    }
}
