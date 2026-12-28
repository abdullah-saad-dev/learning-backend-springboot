package com.example.demo.ratelimit;

import com.example.demo.ratelimit.port.RateLimiter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

/**
 * Declares {@link RateLimitFilter} and disables automatic Servlet container registration
 * so it runs strictly once inside Spring Security's {@code SecurityFilterChain}.
 */
@Configuration
public class RateLimitConfig {

    @Bean
    RateLimitFilter rateLimitFilter(RateLimiter rateLimiter,
                                    RateLimitPolicyResolver policyResolver,
                                    ClientIpResolver clientIpResolver,
                                    RateLimitProperties properties,
                                    ObjectMapper objectMapper) {
        return new RateLimitFilter(rateLimiter, policyResolver, clientIpResolver, properties, objectMapper);
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilterRegistration(RateLimitFilter filter) {
        FilterRegistrationBean<RateLimitFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
