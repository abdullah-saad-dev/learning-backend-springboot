package com.example.demo.ratelimit;

import com.example.demo.ratelimit.port.RateLimitPolicy;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Maps inbound HTTP requests to a rate-limit tier ({@code auth} vs {@code api})
 * or bypasses CORS preflights, docs, Actuator endpoints, and the management port.
 */
@Component
public class RateLimitPolicyResolver {

    private final Environment environment;
    private final RateLimitPolicy authPolicy;
    private final RateLimitPolicy apiPolicy;

    public RateLimitPolicyResolver(RateLimitProperties properties, Environment environment) {
        this.environment = environment;
        this.authPolicy = properties.auth().toPolicy(RateLimitMetrics.TIER_AUTH);
        this.apiPolicy = properties.api().toPolicy(RateLimitMetrics.TIER_API);
    }

    public Optional<RateLimitPolicy> resolve(HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return Optional.empty();
        }
        if (isManagementPort(request)) {
            return Optional.empty();
        }
        String uri = request.getRequestURI();
        if (uri == null || isBypassedPath(uri)) {
            return Optional.empty();
        }
        if (isAuthTierPath(uri)) {
            return Optional.of(authPolicy);
        }
        if (uri.startsWith("/api/") || uri.startsWith("/auth/")) {
            return Optional.of(apiPolicy);
        }
        return Optional.empty();
    }

    private boolean isManagementPort(HttpServletRequest request) {
        Integer mgmtPort = environment.getProperty("local.management.port", Integer.class);
        if (mgmtPort == null) {
            mgmtPort = environment.getProperty("management.server.port", Integer.class);
        }
        Integer appPort = environment.getProperty("local.server.port", Integer.class);
        if (appPort == null) {
            appPort = environment.getProperty("server.port", Integer.class, 8080);
        }
        return mgmtPort != null && !mgmtPort.equals(appPort) && request.getLocalPort() == mgmtPort;
    }

    private static boolean isBypassedPath(String uri) {
        return uri.equals("/actuator")
                || uri.startsWith("/actuator/")
                || uri.equals("/docs")
                || uri.startsWith("/docs/")
                || uri.equals("/v3/api-docs")
                || uri.startsWith("/v3/api-docs/")
                || uri.equals("/swagger-ui")
                || uri.startsWith("/swagger-ui/")
                || uri.equals("/swagger-ui.html");
    }

    private static boolean isAuthTierPath(String uri) {
        return uri.equals("/auth/login")
                || uri.equals("/auth/signup")
                || uri.startsWith("/auth/otp/");
    }
}
