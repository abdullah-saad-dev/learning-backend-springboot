package com.example.demo.ratelimit;

import com.example.demo.ratelimit.port.RateLimitPolicy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitPolicyResolverTest {

    private RateLimitPolicyResolver resolver;

    @BeforeEach
    void setUp() {
        RateLimitProperties properties = new RateLimitProperties(
                true,
                true,
                new RateLimitProperties.Tier(10, 10, Duration.ofMinutes(1)),
                new RateLimitProperties.Tier(60, 10, Duration.ofSeconds(1))
        );
        MockEnvironment env = new MockEnvironment()
                .withProperty("server.port", "8080")
                .withProperty("management.server.port", "8090");
        resolver = new RateLimitPolicyResolver(properties, env);
    }

    @Test
    void mapsCredentialAndOtpEndpointsToAuthTier() {
        for (String path : new String[]{"/auth/login", "/auth/signup", "/auth/otp/send", "/auth/otp/verify"}) {
            Optional<RateLimitPolicy> policy = resolver.resolve(request("POST", path, 8080));
            assertThat(policy).isPresent();
            assertThat(policy.get().tier()).isEqualTo(RateLimitMetrics.TIER_AUTH);
            assertThat(policy.get().capacity()).isEqualTo(10);
        }
    }

    @Test
    void mapsApiAndNonCredentialAuthEndpointsToApiTier() {
        for (String path : new String[]{"/api/tasks", "/api/projects/123", "/auth/me", "/auth/refresh", "/auth/logout"}) {
            Optional<RateLimitPolicy> policy = resolver.resolve(request("GET", path, 8080));
            assertThat(policy).isPresent();
            assertThat(policy.get().tier()).isEqualTo(RateLimitMetrics.TIER_API);
            assertThat(policy.get().capacity()).isEqualTo(60);
        }
    }

    @Test
    void bypassesOptionsPreflightDocsActuatorAndManagementPort() {
        assertThat(resolver.resolve(request("OPTIONS", "/auth/login", 8080))).isEmpty();
        assertThat(resolver.resolve(request("OPTIONS", "/api/tasks", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/actuator/health", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/actuator/prometheus", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/docs", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/docs/index.html", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/v3/api-docs", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/swagger-ui/index.html", 8080))).isEmpty();
        assertThat(resolver.resolve(request("GET", "/api/tasks", 8090))).isEmpty();
    }

    private static MockHttpServletRequest request(String method, String uri, int localPort) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setLocalPort(localPort);
        return request;
    }
}
