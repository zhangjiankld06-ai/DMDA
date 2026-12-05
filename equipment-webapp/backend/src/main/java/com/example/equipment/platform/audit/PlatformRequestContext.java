package com.example.equipment.platform.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/** 每个服务端请求生成一个审计关联号，绝不读取客户端提供的关联号。 */
@Component
public class PlatformRequestContext extends OncePerRequestFilter {

    private static final ThreadLocal<String> CURRENT_REQUEST_ID = new ThreadLocal<>();

    public String currentRequestId() {
        String requestId = CURRENT_REQUEST_ID.get();
        return requestId != null ? requestId : UUID.randomUUID().toString();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        CURRENT_REQUEST_ID.set(UUID.randomUUID().toString());
        try {
            filterChain.doFilter(request, response);
        } finally {
            CURRENT_REQUEST_ID.remove();
        }
    }
}
