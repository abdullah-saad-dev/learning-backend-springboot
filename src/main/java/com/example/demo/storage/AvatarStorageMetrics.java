package com.example.demo.storage;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Centralizes registration and recording of avatar object storage Micrometer metrics.
 */
@Component
public class AvatarStorageMetrics {

    private final MeterRegistry meterRegistry;
    private final Counter uploadsCounter;
    private final Counter deletesCounter;
    private final Counter rejectedCounter;
    private final Counter errorsCounter;

    public AvatarStorageMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.uploadsCounter = Counter.builder("storage.avatars.uploads")
                .description("Avatar images successfully uploaded to object storage")
                .register(meterRegistry);
        this.deletesCounter = Counter.builder("storage.avatars.deletes")
                .description("Avatar images deleted from object storage")
                .register(meterRegistry);
        this.rejectedCounter = Counter.builder("storage.avatars.rejected")
                .description("Avatar uploads rejected by validation or image decoding")
                .register(meterRegistry);
        this.errorsCounter = Counter.builder("storage.avatars.errors")
                .description("Object storage operation errors for avatars")
                .register(meterRegistry);
    }

    public void registerHealthGauge(Supplier<Number> healthSupplier) {
        Gauge.builder("storage.avatars.health", healthSupplier)
                .description("Current avatar object storage health state (1=UP, 0=DEGRADED)")
                .register(meterRegistry);
    }

    public void recordUpload() {
        uploadsCounter.increment();
    }

    public void recordDelete() {
        deletesCounter.increment();
    }

    public void recordRejected() {
        rejectedCounter.increment();
    }

    public void recordError() {
        errorsCounter.increment();
    }
}
