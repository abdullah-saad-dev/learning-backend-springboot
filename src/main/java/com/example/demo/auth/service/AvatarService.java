package com.example.demo.auth.service;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.dto.UserProfileResponse;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.TransactionAwareCacheEvictor;
import com.example.demo.storage.AvatarImageProcessor;
import com.example.demo.storage.StoredAvatar;
import com.example.demo.storage.port.AvatarStorage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * Coordinates avatar validation, object-storage upload outside any database transaction,
 * atomic database URL swap, compensating orphan cleanup on failure, and best-effort
 * deletion of replaced/removed objects.
 * <p>
 * Depends strictly on the {@link AvatarStorage} port (zero cloud SDK imports).
 */
@Slf4j
@Service
public class AvatarService {

    private static final String JPEG_CONTENT_TYPE = "image/jpeg";

    private final UserRepository userRepository;
    private final AppSecurityContext securityContext;
    private final AvatarImageProcessor imageProcessor;
    private final AvatarStorage avatarStorage;
    private final TransactionTemplate transactionTemplate;
    private final TransactionAwareCacheEvictor cacheEvictor;

    public AvatarService(UserRepository userRepository,
                         AppSecurityContext securityContext,
                         AvatarImageProcessor imageProcessor,
                         AvatarStorage avatarStorage,
                         TransactionTemplate transactionTemplate,
                         TransactionAwareCacheEvictor cacheEvictor) {
        this.userRepository = userRepository;
        this.securityContext = securityContext;
        this.imageProcessor = imageProcessor;
        this.avatarStorage = avatarStorage;
        this.transactionTemplate = transactionTemplate;
        this.cacheEvictor = cacheEvictor;
    }

    public UserProfileResponse uploadMyAvatar(byte[] rawBytes) {
        UUID userId = securityContext.getCurrentUserId();
        byte[] sanitizedJpeg = imageProcessor.sanitizeToJpeg(rawBytes);

        // Perform object-storage I/O outside any DB transaction so HikariCP connections are never held.
        StoredAvatar stored = avatarStorage.store(userId, sanitizedJpeg, JPEG_CONTENT_TYPE);
        AvatarUpdateResult result;
        try {
            result = transactionTemplate.execute(status -> {
                User user = userRepository.findById(userId)
                        .orElseThrow(() -> new UsernameNotFoundException("the signed-in user no longer exists"));
                String previousUrl = user.getAvatarUrl();
                user.setAvatarUrl(stored.publicUrl());
                User saved = userRepository.saveAndFlush(user);
                return new AvatarUpdateResult(previousUrl, UserProfileResponse.of(saved));
            });
        } catch (RuntimeException ex) {
            // Compensating cleanup: avoid leaving an orphan file if the DB update fails.
            avatarStorage.deleteQuietly(stored.objectKey());
            throw ex;
        }

        cacheEvictor.evictAfterCommit(CacheNamespaces.USER_PROFILE, userId.toString());
        deletePreviousQuietly(result.previousUrl());
        log.atInfo()
                .setMessage("user avatar updated")
                .addKeyValue("userId", userId)
                .addKeyValue("objectKey", stored.objectKey())
                .log();
        return result.profile();
    }

    public UserProfileResponse deleteMyAvatar() {
        UUID userId = securityContext.getCurrentUserId();
        AvatarUpdateResult result = transactionTemplate.execute(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new UsernameNotFoundException("the signed-in user no longer exists"));
            String previousUrl = user.getAvatarUrl();
            user.setAvatarUrl(null);
            User saved = userRepository.saveAndFlush(user);
            return new AvatarUpdateResult(previousUrl, UserProfileResponse.of(saved));
        });

        cacheEvictor.evictAfterCommit(CacheNamespaces.USER_PROFILE, userId.toString());
        deletePreviousQuietly(result.previousUrl());
        log.atInfo()
                .setMessage("user avatar removed")
                .addKeyValue("userId", userId)
                .log();
        return result.profile();
    }

    private void deletePreviousQuietly(String previousUrl) {
        avatarStorage.extractManagedKey(previousUrl)
                .ifPresent(avatarStorage::deleteQuietly);
    }

    private record AvatarUpdateResult(String previousUrl, UserProfileResponse profile) {
    }
}
