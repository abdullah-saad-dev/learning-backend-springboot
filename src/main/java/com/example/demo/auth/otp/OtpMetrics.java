package com.example.demo.auth.otp;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Provider-agnostic Micrometer metrics for signup OTP delivery, verification,
 * brute-force lockout, and backing store health.
 */
@Component
public class OtpMetrics {

    private final MeterRegistry meterRegistry;
    private final Counter sentCounter;
    private final Counter sendFailuresCounter;
    private final Counter verifiedCounter;
    private final Counter invalidCounter;
    private final Counter lockoutsCounter;
    private final Counter storeErrorsCounter;

    public OtpMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.sentCounter = Counter.builder("auth.otp.sent")
                .description("Synchronous signup OTP verification emails sent successfully")
                .register(meterRegistry);
        this.sendFailuresCounter = Counter.builder("auth.otp.send.failures")
                .description("Synchronous signup OTP verification emails that failed SMTP delivery")
                .register(meterRegistry);
        this.verifiedCounter = Counter.builder("auth.otp.verified")
                .description("Signup OTP verification codes successfully validated")
                .register(meterRegistry);
        this.invalidCounter = Counter.builder("auth.otp.invalid")
                .description("Signup OTP verification attempts rejected as invalid or expired")
                .register(meterRegistry);
        this.lockoutsCounter = Counter.builder("auth.otp.lockouts")
                .description("Signup OTP codes invalidated after exceeding maximum failed attempts")
                .register(meterRegistry);
        this.storeErrorsCounter = Counter.builder("auth.otp.store.errors")
                .description("Errors raised by the active OtpStore adapter")
                .register(meterRegistry);
    }

    public void registerHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("auth.otp.store.health", healthSupplier)
                .description("Current signup OTP store health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordSent() {
        sentCounter.increment();
    }

    public void recordSendFailure() {
        sendFailuresCounter.increment();
    }

    public void recordVerified() {
        verifiedCounter.increment();
    }

    public void recordInvalid() {
        invalidCounter.increment();
    }

    public void recordLockout() {
        lockoutsCounter.increment();
    }

    public void recordStoreError() {
        storeErrorsCounter.increment();
    }
}
