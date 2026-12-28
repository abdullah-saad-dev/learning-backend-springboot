package com.example.demo.ratelimit;

import com.example.demo.MockMvcSecurity;
import com.example.demo.PostgresTestContainer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "app.ratelimit.test-strict=true",
        "app.ratelimit.auth.capacity=3",
        "app.ratelimit.auth.refill-tokens=1",
        "app.ratelimit.auth.refill-period=10s",
        "app.ratelimit.api.capacity=4",
        "app.ratelimit.api.refill-tokens=2",
        "app.ratelimit.api.refill-period=10s"
})
@AutoConfigureMockMvc
@Import({PostgresTestContainer.class, MockMvcSecurity.class, RateLimitIntegrationTest.MovableClockConfig.class})
class RateLimitIntegrationTest {

    private static final String LOGIN_BODY = "{\"email\":\"nobody@example.com\",\"password\":\"wrong\"}";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private MeterRegistry meterRegistry;
    @Autowired
    private MutableClock clock;
    @Autowired
    @Qualifier("rateLimiterCircuitBreaker")
    private CircuitBreaker rateLimiterCircuitBreaker;

    @BeforeEach
    void setUp() {
        rateLimiterCircuitBreaker.reset();
        clock.reset();
        clearRateLimitKeys();
    }

    @AfterEach
    void tearDown() {
        rateLimiterCircuitBreaker.reset();
        clearRateLimitKeys();
    }

    @Test
    void authTierExhaustsBurstReturnsProblemDetail429AndRefillsDeterministically() throws Exception {
        for (int expectedRemaining : new int[]{2, 1, 0}) {
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-RateLimit-Limit", "3"))
                    .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(expectedRemaining)))
                    .andExpect(header().exists("X-RateLimit-Reset"));
        }

        String retryAfter = mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("X-RateLimit-Limit", "3"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(header().exists("X-RateLimit-Reset"))
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.title").value("Too Many Requests"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.instance").value("/auth/login"))
                .andReturn()
                .getResponse()
                .getHeader("Retry-After");

        assertThat(Long.parseLong(retryAfter)).isGreaterThanOrEqualTo(1L);

        // Advance clock by 10 seconds -> exactly 1 token refilled
        clock.advance(Duration.ofSeconds(10));

        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-RateLimit-Limit", "3"))
                .andExpect(header().string("X-RateLimit-Remaining", "0"));

        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void separatesAuthAndApiBucketsAndIsolatesDistinctClientIps() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY)
                            .with(req -> {
                                req.setRemoteAddr("198.51.100.1");
                                return req;
                            }))
                    .andExpect(status().isUnauthorized());
        }

        // Auth bucket for 198.51.100.1 is empty
        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY)
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.1");
                            return req;
                        }))
                .andExpect(status().isTooManyRequests());

        // API bucket for the SAME IP still has full capacity (4)
        mvc.perform(get("/api/tasks")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.1");
                            return req;
                        }))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-RateLimit-Limit", "4"))
                .andExpect(header().string("X-RateLimit-Remaining", "3"));

        // Auth bucket for a DIFFERENT IP still has full capacity (3)
        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY)
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.2");
                            return req;
                        }))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-RateLimit-Limit", "3"))
                .andExpect(header().string("X-RateLimit-Remaining", "2"));
    }

    @Test
    void resistsSpoofedForwardedForBehindProxyAndIgnoresHeadersFromPublicRemoteAddr() throws Exception {
        // Behind private proxy (127.0.0.1), varying leftmost spoofed IP shares rightmost public IP bucket
        String[] spoofedChains = {
                "1.1.1.1, 203.0.113.10",
                "2.2.2.2, 203.0.113.10",
                "3.3.3.3, 203.0.113.10"
        };
        for (int i = 0; i < spoofedChains.length; i++) {
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY)
                            .header("X-Forwarded-For", spoofedChains[i]))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(2 - i)));
        }

        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY)
                        .header("X-Forwarded-For", "4.4.4.4, 203.0.113.10"))
                .andExpect(status().isTooManyRequests());

        // Direct public remoteAddr ignores X-Forwarded-For completely
        for (int i = 0; i < 3; i++) {
            int idx = i;
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY)
                            .header("X-Forwarded-For", "203.0.113." + (50 + idx))
                            .with(req -> {
                                req.setRemoteAddr("198.51.100.7");
                                return req;
                            }))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(2 - idx)));
        }

        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY)
                        .header("X-Forwarded-For", "203.0.113.99")
                        .with(req -> {
                            req.setRemoteAddr("198.51.100.7");
                            return req;
                        }))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void corsOptionsPreflightBypassesRateLimitEvenWhenBucketIsExhausted() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY))
                    .andExpect(status().isUnauthorized());
        }

        mvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(LOGIN_BODY))
                .andExpect(status().isTooManyRequests());

        mvc.perform(options("/auth/login")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-RateLimit-Limit"));
    }

    @Test
    void failsOpenWhenCircuitBreakerIsOpenAndIncrementsFailOpenMetric() throws Exception {
        double failOpenBefore = meterRegistry.get("ratelimit.requests")
                .tag("tier", "auth")
                .tag("outcome", "fail_open")
                .counter()
                .count();

        rateLimiterCircuitBreaker.transitionToOpenState();

        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(LOGIN_BODY))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().doesNotExist("X-RateLimit-Limit"))
                    .andExpect(header().doesNotExist("X-RateLimit-Remaining"));
        }

        double failOpenAfter = meterRegistry.get("ratelimit.requests")
                .tag("tier", "auth")
                .tag("outcome", "fail_open")
                .counter()
                .count();
        assertThat(failOpenAfter).isEqualTo(failOpenBefore + 5.0);
    }

    private void clearRateLimitKeys() {
        Set<String> keys = redisTemplate.keys("managable:ratelimit:*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MovableClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock {
        private static final Instant START = Instant.parse("2026-12-28T12:00:00Z");
        private Instant current = START;

        void reset() {
            current = START;
        }

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
