package com.example.demo.cache;

import com.example.demo.cache.port.ReadCache;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CacheAsideLoaderTest {

    @Test
    void coalescesConcurrentMissesIntoSingleDbCall() throws Exception {
        int threads = 32;
        FakeReadCache fakeCache = new FakeReadCache();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReadCacheMetrics metrics = new ReadCacheMetrics(registry);
        ReadCacheTtlProperties ttlProps = new ReadCacheTtlProperties(
                Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(5), 0.10);
        CacheAsideLoader loader = new CacheAsideLoader(fakeCache, metrics, ttlProps);

        AtomicInteger dbCalls = new AtomicInteger();
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch releaseLeader = new CountDownLatch(1);
        CountDownLatch startAll = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startAll.await();
                    return loader.getOrLoad(
                            CacheNamespaces.PROJECT_MEMBERS,
                            "project-1",
                            String.class,
                            Duration.ofMinutes(5),
                            () -> {
                                dbCalls.incrementAndGet();
                                leaderEntered.countDown();
                                try {
                                    releaseLeader.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(ex);
                                }
                                return "member-list-payload";
                            }
                    );
                }));
            }

            startAll.countDown();
            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();
            // Give follower threads time to join the in-flight CompletableFuture.
            Thread.sleep(100);
            releaseLeader.countDown();

            for (Future<String> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("member-list-payload");
            }
        }

        assertThat(dbCalls.get()).isEqualTo(1);
        assertThat(loader.inFlightCount()).isZero();
        double coalesced = registry.get("cache.coalesced")
                .tag("cache", CacheNamespaces.PROJECT_MEMBERS)
                .counter()
                .count();
        assertThat(coalesced).isEqualTo(threads - 1);
    }

    @Test
    void propagatesOriginalRuntimeExceptionToFollowersAndCleansUpInFlight() throws Exception {
        int threads = 8;
        FakeReadCache fakeCache = new FakeReadCache();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ReadCacheMetrics metrics = new ReadCacheMetrics(registry);
        ReadCacheTtlProperties ttlProps = new ReadCacheTtlProperties(
                Duration.ofMinutes(10), Duration.ofMinutes(5), Duration.ofMinutes(5), 0.10);
        CacheAsideLoader loader = new CacheAsideLoader(fakeCache, metrics, ttlProps);

        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch releaseLeader = new CountDownLatch(1);
        CountDownLatch startAll = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    startAll.await();
                    loader.getOrLoad(
                            CacheNamespaces.USER_PROFILE,
                            "user-1",
                            String.class,
                            Duration.ofMinutes(10),
                            () -> {
                                leaderEntered.countDown();
                                try {
                                    releaseLeader.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                                throw new IllegalStateException("boom");
                            }
                    );
                    return null;
                }));
            }

            startAll.countDown();
            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(50);
            releaseLeader.countDown();

            for (Future<?> future : futures) {
                assertThatThrownBy(() -> future.get(5, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("boom");
            }
        }

        assertThat(loader.inFlightCount()).isZero();

        // Subsequent call must retry cleanly instead of sticking on a failed future.
        String recovered = loader.getOrLoad(
                CacheNamespaces.USER_PROFILE,
                "user-1",
                String.class,
                Duration.ofMinutes(10),
                () -> "recovered"
        );
        assertThat(recovered).isEqualTo("recovered");
    }

    @Test
    void appliesBoundedTtlJitter() {
        Duration base = Duration.ofMinutes(5); // 300_000 ms
        FakeReadCache cache = new FakeReadCache();
        ReadCacheMetrics metrics = new ReadCacheMetrics(new SimpleMeterRegistry());
        ReadCacheTtlProperties ttlProps = new ReadCacheTtlProperties(base, base, base, 0.10);

        CacheAsideLoader minLoader = new CacheAsideLoader(cache, metrics, ttlProps, () -> -1.0);
        minLoader.getOrLoad(CacheNamespaces.PROJECT_ROLE, "k1", String.class, base, () -> "MEMBER");
        assertThat(cache.lastTtl.get()).isEqualTo(Duration.ofSeconds(270));

        CacheAsideLoader maxLoader = new CacheAsideLoader(cache, metrics, ttlProps, () -> 1.0);
        maxLoader.getOrLoad(CacheNamespaces.PROJECT_ROLE, "k2", String.class, base, () -> "MANAGER");
        assertThat(cache.lastTtl.get()).isEqualTo(Duration.ofSeconds(330));

        ReadCacheTtlProperties noJitterProps = new ReadCacheTtlProperties(base, base, base, 0.0);
        CacheAsideLoader exactLoader = new CacheAsideLoader(cache, metrics, noJitterProps, () -> 0.75);
        exactLoader.getOrLoad(CacheNamespaces.PROJECT_ROLE, "k3", String.class, base, () -> "NONE");
        assertThat(cache.lastTtl.get()).isEqualTo(base);
    }

    private static final class FakeReadCache implements ReadCache {
        private final ConcurrentHashMap<String, Object> store = new ConcurrentHashMap<>();
        private final AtomicReference<Duration> lastTtl = new AtomicReference<>();

        @Override
        public <T> Optional<T> get(String namespace, String key, Class<T> type) {
            Object val = store.get(namespace + ":" + key);
            return val == null ? Optional.empty() : Optional.of(type.cast(val));
        }

        @Override
        public <T> Optional<List<T>> getList(String namespace, String key, Class<T> elementType) {
            return Optional.empty();
        }

        @Override
        public void put(String namespace, String key, Object value, Duration ttl) {
            lastTtl.set(ttl);
            store.put(namespace + ":" + key, value);
        }

        @Override
        public void evict(String namespace, String key) {
            store.remove(namespace + ":" + key);
        }

        @Override
        public void evictAll(String namespace, Collection<String> keys) {
            for (String key : keys) {
                store.remove(namespace + ":" + key);
            }
        }
    }
}
