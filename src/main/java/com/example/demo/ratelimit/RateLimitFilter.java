package com.example.demo.ratelimit;

import com.example.demo.ratelimit.port.RateLimitDecision;
import com.example.demo.ratelimit.port.RateLimitPolicy;
import com.example.demo.ratelimit.port.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Servlet filter enforcing distributed rate limits before JWT verification and
 * emitting RFC 7807 {@code 429 Too Many Requests} responses with standard headers.
 * Registered exclusively inside {@code SecurityFilterChain} via {@link RateLimitConfig}
 * (auto-registration is disabled so it runs once per request).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String HEADER_LIMIT = "X-RateLimit-Limit";
    private static final String HEADER_REMAINING = "X-RateLimit-Remaining";
    private static final String HEADER_RESET = "X-RateLimit-Reset";

    private final RateLimiter rateLimiter;
    private final RateLimitPolicyResolver policyResolver;
    private final ClientIpResolver clientIpResolver;
    private final RateLimitProperties properties;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimiter rateLimiter,
                           RateLimitPolicyResolver policyResolver,
                           ClientIpResolver clientIpResolver,
                           RateLimitProperties properties,
                           ObjectMapper objectMapper) {
        this.rateLimiter = rateLimiter;
        this.policyResolver = policyResolver;
        this.clientIpResolver = clientIpResolver;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!Boolean.TRUE.equals(properties.enabled())) {
            chain.doFilter(request, response);
            return;
        }
        Optional<RateLimitPolicy> maybePolicy = policyResolver.resolve(request);
        if (maybePolicy.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }

        RateLimitPolicy policy = maybePolicy.get();
        String clientIp = clientIpResolver.resolve(request);
        RateLimitDecision decision = rateLimiter.consume(clientIp, policy);

        if (decision.allowed()) {
            if (!decision.failOpen()) {
                response.setHeader(HEADER_LIMIT, String.valueOf(decision.limit()));
                response.setHeader(HEADER_REMAINING, String.valueOf(decision.remaining()));
                response.setHeader(HEADER_RESET, String.valueOf(decision.resetEpochSeconds()));
            }
            chain.doFilter(request, response);
            return;
        }

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HEADER_LIMIT, String.valueOf(decision.limit()));
        response.setHeader(HEADER_REMAINING, "0");
        response.setHeader(HEADER_RESET, String.valueOf(decision.resetEpochSeconds()));
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.TOO_MANY_REQUESTS,
                "Rate limit exceeded. Please retry after " + decision.retryAfterSeconds() + " seconds.");
        problem.setTitle("Too Many Requests");
        problem.setInstance(URI.create(request.getRequestURI()));
        response.getWriter().write(objectMapper.writeValueAsString(problem));
    }
}
