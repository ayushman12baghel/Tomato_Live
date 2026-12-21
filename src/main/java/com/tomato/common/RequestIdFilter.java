package com.tomato.common;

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
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Request-Id";
    public static final String ATTR_NAME = "requestId";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String incoming = request.getHeader(HEADER_NAME);
        String requestId = (incoming != null && !incoming.isBlank() && incoming.length() <= 128)
                ? incoming.trim()
                : UUID.randomUUID().toString();

        request.setAttribute(ATTR_NAME, requestId);
        response.setHeader(HEADER_NAME, requestId);
        MDC.put(ATTR_NAME, requestId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(ATTR_NAME);
        }
    }

    public static String currentId(HttpServletRequest request) {
        Object attr = request.getAttribute(ATTR_NAME);
        return attr instanceof String s ? s : "unknown";
    }
}
