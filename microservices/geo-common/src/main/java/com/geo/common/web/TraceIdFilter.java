package com.geo.common.web;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 为每个请求生成或复用 TraceId，写入日志 MDC 和响应头。
 *
 * 作用：
 * 1. 同一请求内的所有日志都带同一个 traceId，排障时可以直接 grep；
 * 2. 前端或上游服务传入 X-Request-Id 时直接复用，便于串起一次完整调用；
 * 3. 网关转发时会把 X-Request-Id 透传给下游服务，下游继续沿用。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter implements Filter {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER = "X-Request-Id";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(request instanceof HttpServletRequest httpRequest)
                || !(response instanceof HttpServletResponse httpResponse)) {
            chain.doFilter(request, response);
            return;
        }

        String traceId = httpRequest.getHeader(HEADER);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        String finalTraceId = traceId;

        MDC.put(MDC_KEY, finalTraceId);
        httpResponse.setHeader(HEADER, finalTraceId);
        try {
            chain.doFilter(new HttpServletRequestWrapper(httpRequest) {
                @Override
                public String getHeader(String name) {
                    if (HEADER.equalsIgnoreCase(name)) {
                        return finalTraceId;
                    }
                    return super.getHeader(name);
                }

                @Override
                public Enumeration<String> getHeaders(String name) {
                    if (HEADER.equalsIgnoreCase(name)) {
                        return Collections.enumeration(List.of(finalTraceId));
                    }
                    return super.getHeaders(name);
                }

                @Override
                public Enumeration<String> getHeaderNames() {
                    Set<String> names = new LinkedHashSet<>();
                    Enumeration<String> original = super.getHeaderNames();
                    if (original != null) {
                        names.addAll(Collections.list(original));
                    }
                    names.add(HEADER);
                    return Collections.enumeration(names);
                }
            }, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }
}
