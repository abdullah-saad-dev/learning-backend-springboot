package com.example.demo.cache;

import com.example.demo.cache.port.ReadCache;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Defers {@link ReadCache} evictions until the surrounding database transaction commits,
 * preventing rolled-back transactions from invalidating valid entries and eliminating
 * pre-commit concurrent read races. Falls back to immediate eviction when invoked
 * outside an active transaction.
 */
@Component
public class TransactionAwareCacheEvictor {

    private final ReadCache readCache;

    public TransactionAwareCacheEvictor(ReadCache readCache) {
        this.readCache = readCache;
    }

    public void evictAfterCommit(String namespace, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        runAfterCommit(() -> readCache.evict(namespace, key));
    }

    public void evictAllAfterCommit(String namespace, Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        Set<String> deduplicated = new LinkedHashSet<>();
        for (String key : keys) {
            if (key != null && !key.isBlank()) {
                deduplicated.add(key);
            }
        }
        if (deduplicated.isEmpty()) {
            return;
        }
        List<String> snapshot = List.copyOf(deduplicated);
        runAfterCommit(() -> readCache.evictAll(namespace, snapshot));
    }

    private static void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
