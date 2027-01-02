package com.example.demo.storage.infrastructure.s3;

import com.example.demo.storage.AvatarStorageMetrics;
import com.example.demo.storage.StoredAvatar;
import com.example.demo.storage.exceptions.AvatarStorageUnavailableException;
import com.example.demo.storage.port.AvatarStorage;
import com.example.demo.tracing.port.TraceContextPropagator;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutBucketPolicyRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AWS S3 SDK v2 adapter implementing {@link AvatarStorage} (works against MinIO locally
 * and AWS S3 / Cloudflare R2 in production). Protected by the {@code avatar-storage}
 * Resilience4j circuit breaker.
 */
@Slf4j
@Component
public class S3AvatarStorage implements AvatarStorage {

    static final String KEY_PREFIX = "avatars/";
    private static final String CACHE_CONTROL_IMMUTABLE = "public, max-age=31536000, immutable";

    private final S3Client s3Client;
    private final S3StorageProperties properties;
    private final AvatarStorageMetrics metrics;
    private final CircuitBreaker circuitBreaker;
    private final TraceContextPropagator traceContextPropagator;
    private final String normalizedPublicBaseUrl;
    private final AtomicBoolean bucketReady = new AtomicBoolean(false);

    public S3AvatarStorage(S3Client s3Client,
                           S3StorageProperties properties,
                           AvatarStorageMetrics metrics,
                           @Qualifier("avatarStorageCircuitBreaker") CircuitBreaker circuitBreaker) {
        this(s3Client, properties, metrics, circuitBreaker, TraceContextPropagator.NO_OP);
    }

    @Autowired
    public S3AvatarStorage(S3Client s3Client,
                           S3StorageProperties properties,
                           AvatarStorageMetrics metrics,
                           @Qualifier("avatarStorageCircuitBreaker") CircuitBreaker circuitBreaker,
                           TraceContextPropagator traceContextPropagator) {
        this.s3Client = s3Client;
        this.properties = properties;
        this.metrics = metrics;
        this.circuitBreaker = circuitBreaker;
        this.traceContextPropagator = traceContextPropagator != null
                ? traceContextPropagator
                : TraceContextPropagator.NO_OP;
        this.normalizedPublicBaseUrl = trimTrailingSlash(properties.publicBaseUrl());
    }

    @PostConstruct
    void initBucketBestEffort() {
        if (!properties.autoCreateBucket()) {
            return;
        }
        try {
            ensureBucketReady();
        } catch (Exception ex) {
            log.atWarn()
                    .setMessage("Avatar bucket initialization deferred because object storage is not ready yet")
                    .addKeyValue("bucket", properties.bucket())
                    .setCause(ex)
                    .log();
        }
    }

    @Override
    public StoredAvatar store(UUID userId, byte[] imageBytes, String contentType) {
        String key = KEY_PREFIX + userId + "/" + UUID.randomUUID() + ".jpg";
        try {
            circuitBreaker.executeRunnable(() -> {
                if (properties.autoCreateBucket()) {
                    ensureBucketReady();
                }
                PutObjectRequest request = PutObjectRequest.builder()
                        .bucket(properties.bucket())
                        .key(key)
                        .contentType(contentType)
                        .cacheControl(CACHE_CONTROL_IMMUTABLE)
                        .build();
                traceContextPropagator.callInSpan("s3.put_object",
                        Map.of("s3.bucket", properties.bucket()),
                        () -> {
                            s3Client.putObject(request, RequestBody.fromBytes(imageBytes));
                            return null;
                        });
            });
            metrics.recordUpload();
            return new StoredAvatar(key, buildPublicUrl(key));
        } catch (CallNotPermittedException ex) {
            throw new AvatarStorageUnavailableException("Avatar storage is temporarily unavailable", ex);
        } catch (RuntimeException ex) {
            metrics.recordError();
            throw new AvatarStorageUnavailableException("Failed to upload avatar to object storage", ex);
        }
    }

    @Override
    public void delete(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            circuitBreaker.executeRunnable(() ->
                    traceContextPropagator.callInSpan("s3.delete_object",
                            Map.of("s3.bucket", properties.bucket()),
                            () -> {
                                s3Client.deleteObject(DeleteObjectRequest.builder()
                                        .bucket(properties.bucket())
                                        .key(objectKey)
                                        .build());
                                return null;
                            })
            );
            metrics.recordDelete();
        } catch (CallNotPermittedException ex) {
            throw new AvatarStorageUnavailableException("Avatar storage circuit breaker is open", ex);
        } catch (RuntimeException ex) {
            metrics.recordError();
            throw new AvatarStorageUnavailableException("Failed to delete avatar object from storage", ex);
        }
    }

    @Override
    public void deleteQuietly(String objectKey) {
        try {
            delete(objectKey);
        } catch (AvatarStorageUnavailableException ex) {
            log.atWarn()
                    .setMessage("Best-effort avatar delete failed; continuing")
                    .addKeyValue("objectKey", objectKey)
                    .setCause(ex)
                    .log();
        }
    }

    @Override
    public Optional<String> extractManagedKey(String avatarUrl) {
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return Optional.empty();
        }
        String prefix = normalizedPublicBaseUrl + "/";
        if (!avatarUrl.startsWith(prefix)) {
            return Optional.empty();
        }
        String suffix = avatarUrl.substring(prefix.length());
        if (suffix.isBlank() || suffix.contains("..") || suffix.contains("?") || suffix.contains("#")) {
            return Optional.empty();
        }
        return Optional.of(KEY_PREFIX + suffix);
    }

    boolean checkHealth() {
        if (properties.autoCreateBucket() && !bucketReady.get()) {
            ensureBucketReady();
        }
        s3Client.headBucket(HeadBucketRequest.builder().bucket(properties.bucket()).build());
        return true;
    }

    private synchronized void ensureBucketReady() {
        if (bucketReady.get()) {
            return;
        }
        String bucket = properties.bucket();
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            bucketReady.set(true);
        } catch (NoSuchBucketException ex) {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            s3Client.putBucketPolicy(PutBucketPolicyRequest.builder()
                    .bucket(bucket)
                    .policy(publicReadAvatarsPolicy(bucket))
                    .build());
            bucketReady.set(true);
            log.atInfo()
                    .setMessage("created avatar bucket with public read policy on avatars/*")
                    .addKeyValue("bucket", bucket)
                    .log();
        }
    }

    private String buildPublicUrl(String key) {
        String relative = key.startsWith(KEY_PREFIX) ? key.substring(KEY_PREFIX.length()) : key;
        return normalizedPublicBaseUrl + "/" + relative;
    }

    private static String publicReadAvatarsPolicy(String bucket) {
        return """
                {
                  "Version": "2012-10-17",
                  "Statement": [
                    {
                      "Sid": "PublicReadAvatars",
                      "Effect": "Allow",
                      "Principal": "*",
                      "Action": ["s3:GetObject"],
                      "Resource": ["arn:aws:s3:::%s/avatars/*"]
                    }
                  ]
                }
                """.formatted(bucket);
    }

    private static String trimTrailingSlash(String value) {
        String trimmed = value.trim();
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
