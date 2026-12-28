package com.example.demo.auth.revocation;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Centralizes registration and recording of JWT revocation Micrometer metrics.
 */
@Component
public class AuthRevocationMetrics {

    public static final String SCOPE_TOKEN = "token";
    public static final String SCOPE_USER = "user";

    private final MeterRegistry meterRegistry;
    private final Counter tokenRevocationsCounter;
    private final Counter userRevocationsCounter;
    private final Counter tokenRejectedCounter;
    private final Counter userRejectedCounter;
    private final Counter failOpenCounter;
    private final Counter errorsCounter;

    public AuthRevocationMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.tokenRevocationsCounter = Counter.builder("auth.jwt.revocations")
                .tag("scope", SCOPE_TOKEN)
                .description("Access tokens individually revoked via jti denylist")
                .register(meterRegistry);
        this.userRevocationsCounter = Counter.builder("auth.jwt.revocations")
                .tag("scope", SCOPE_USER)
                .description("User-wide access token revocations via revoked-before timestamp")
                .register(meterRegistry);
        this.tokenRejectedCounter = Counter.builder("auth.jwt.revoked.rejected")
                .tag("reason", SCOPE_TOKEN)
                .description("Requests rejected because the presented JWT jti was denylisted")
                .register(meterRegistry);
        this.userRejectedCounter = Counter.builder("auth.jwt.revoked.rejected")
                .tag("reason", SCOPE_USER)
                .description("Requests rejected because the presented JWT predated user revocation")
                .register(meterRegistry);
        this.failOpenCounter = Counter.builder("auth.revocation.fail_open")
                .description("JWT revocation checks that failed open because Redis was unavailable")
                .register(meterRegistry);
        this.errorsCounter = Counter.builder("auth.revocation.errors")
                .description("Redis errors during JWT revocation read/write operations")
                .register(meterRegistry);
    }

    public void registerHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("auth.revocation.health", healthSupplier)
                .description("Current JWT revocation store health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordRevocation(String scope) {
        if (SCOPE_USER.equals(scope)) {
            userRevocationsCounter.increment();
        } else {
            tokenRevocationsCounter.increment();
        }
    }

    public void recordRejected(String reason) {
        if (SCOPE_USER.equals(reason)) {
            userRejectedCounter.increment();
        } else {
            tokenRejectedCounter.increment();
        }
    }

    public void recordFailOpen() {
        failOpenCounter.increment();
    }

    public void recordError() {
        errorsCounter.increment();
    }
}
