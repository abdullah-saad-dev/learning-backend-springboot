package com.example.demo;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

import java.util.Set;

/**
 * Keeps shared Testcontainers Redis state isolated across integration tests that truncate
 * PostgreSQL tables between test methods. Never forces an {@link ApplicationContext} to load.
 */
public class ReadCacheTestCleaner extends AbstractTestExecutionListener {

    private static final String CACHE_KEY_PATTERN = "managable:cache:*";

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    @Override
    public void beforeTestMethod(TestContext testContext) {
        cleanup(testContext);
    }

    @Override
    public void afterTestMethod(TestContext testContext) {
        cleanup(testContext);
    }

    private static void cleanup(TestContext testContext) {
        if (!testContext.hasApplicationContext()) {
            return;
        }
        ApplicationContext context = testContext.getApplicationContext();
        if (context.containsBean("readCacheCircuitBreaker")) {
            CircuitBreaker cb = context.getBean("readCacheCircuitBreaker", CircuitBreaker.class);
            cb.reset();
        }
        if (context.getBeanNamesForType(StringRedisTemplate.class).length > 0) {
            try {
                StringRedisTemplate redisTemplate = context.getBean(StringRedisTemplate.class);
                Set<String> keys = redisTemplate.keys(CACHE_KEY_PATTERN);
                if (keys != null && !keys.isEmpty()) {
                    redisTemplate.delete(keys);
                }
            } catch (RuntimeException ignored) {
                // Ignore Redis teardown/connection errors in tests that stop or break Redis intentionally.
            }
        }
    }
}
