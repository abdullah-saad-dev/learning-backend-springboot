package com.example.demo.auth.service;

import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.AppUserDetails;
import com.example.demo.auth.dto.Tokens;
import com.example.demo.auth.dto.RotationResult;
import com.example.demo.auth.dto.UpdateProfileRequest;
import com.example.demo.auth.dto.UserProfileResponse;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.events.UserAccountDeletedEvent;
import com.example.demo.auth.events.UserAccountDeletingEvent;
import com.example.demo.auth.events.UserProfileUpdatedEvent;
import com.example.demo.auth.exceptions.DuplicateEmailsException;
import com.example.demo.auth.exceptions.InvalidPasswordException;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.auth.revocation.port.AccessTokenRevocationStore;
import com.example.demo.cache.CacheAsideLoader;
import com.example.demo.cache.CacheNamespaces;
import com.example.demo.cache.ReadCacheTtlProperties;
import com.example.demo.cache.TransactionAwareCacheEvictor;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
public class AuthService {
    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final RefreshTokenService refreshTokenService;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final AppSecurityContext securityContext;
    private final MailVerificationService mailVerificationService;
    private final AccessTokenRevocationStore revocationStore;
    private final ApplicationEventPublisher eventPublisher;
    private final CacheAsideLoader cacheAsideLoader;
    private final TransactionAwareCacheEvictor cacheEvictor;
    private final ReadCacheTtlProperties cacheTtlProperties;

    public AuthService(UserRepository userRepository,
                       JwtService jwtService,
                       AuthenticationManager authenticationManager,
                       RefreshTokenService refreshTokenService,
                       PasswordEncoder passwordEncoder, Clock clock,
                       AppSecurityContext securityContext,
                       MailVerificationService mailVerificationService,
                       AccessTokenRevocationStore revocationStore,
                       ApplicationEventPublisher eventPublisher,
                       CacheAsideLoader cacheAsideLoader,
                       TransactionAwareCacheEvictor cacheEvictor,
                       ReadCacheTtlProperties cacheTtlProperties) {
        this.userRepository = userRepository;
        this.jwtService = jwtService;
        this.authenticationManager = authenticationManager;
        this.refreshTokenService = refreshTokenService;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.securityContext = securityContext;
        this.mailVerificationService = mailVerificationService;
        this.revocationStore = revocationStore;
        this.eventPublisher = eventPublisher;
        this.cacheAsideLoader = cacheAsideLoader;
        this.cacheEvictor = cacheEvictor;
        this.cacheTtlProperties = cacheTtlProperties;
    }

    /**
     * Authenticates a user's email and password and issues both an access JWT and a refresh token.
     */
    public Tokens login(String email, String password) {
        UsernamePasswordAuthenticationToken authenticationToken =
                new UsernamePasswordAuthenticationToken(email, password);
        Authentication authentication = authenticationManager.authenticate(authenticationToken);
        AppUserDetails userDetails = (AppUserDetails) authentication.getPrincipal();
        User user = userDetails.getUser();
        String accessToken = jwtService.generateToken(user);
        String refreshToken = refreshTokenService.mintToken(user);
        log.atInfo()
                .setMessage("user logged in")
                .addKeyValue("userId", user.getId())
                .log();
        return new Tokens(jwtService.getJwtDetails(accessToken), refreshToken);
    }

    /**
     * Rotates a presented refresh token and mints a fresh access JWT for the token's owner.
     */
    public Tokens refresh(String rawToken) {
        RotationResult rotationResult = refreshTokenService.refresh(rawToken);
        String refreshToken = rotationResult.rawRefreshToken();
        User user = userRepository.findById(rotationResult.userId())
                .orElseThrow(() -> {
                    log.atWarn()
                            .setMessage("refresh token owner no longer exists")
                            .addKeyValue("userId", rotationResult.userId())
                            .log();
                    return new UsernameNotFoundException("the owner of the token doesn't exist anymore");
                });
        log.atDebug()
                .setMessage("user refreshed")
                .addKeyValue("userId", user.getId())
                .log();
        String accessToken = jwtService.generateToken(user);
        return new Tokens(jwtService.getJwtDetails(accessToken), refreshToken);
    }

    /**
     * Generates and dispatches a 6-digit signup verification OTP to the given email address.
     */
    public String sendSignupOtp(String email) {
        return mailVerificationService.sendOtp(email);
    }

    /**
     * Verifies a 6-digit signup OTP for the given email address.
     */
    public void verifySignupOtp(String email, String otp) {
        mailVerificationService.verifyOtp(email, otp);
    }

    /**
     * Registers a new user account without an explicit OTP parameter when none is pending.
     */
    @Transactional
    public void signup(String email, String password, String username) {
        signup(email, password, username, null);
    }

    /**
     * Verifies any pending signup OTP, hashes the user's password, persists the new account,
     * and consumes the OTP best-effort after persistence succeeds.
     */
    @Transactional
    public void signup(String email, String password, String username, String otp) {
        boolean hasOtp = mailVerificationService.verifyForSignup(email, otp);
        try {
            User user = User.builder()
                    .email(email)
                    .password(passwordEncoder.encode(password))
                    .username(username)
                    .enabled(true)
                    .createdAt(clock.instant())
                    .build();
            //save and flush otherwise it will throw outside the try block after the commit,
            // thus we won't be able to wrap it
            userRepository.saveAndFlush(user);
            log.atInfo()
                    .setMessage("user signed up")
                    .addKeyValue("userId", user.getId())
                    .log();
        } catch (DataIntegrityViolationException e) {
            throw new DuplicateEmailsException("this email is already registered", email);
        }
        if (hasOtp) {
            mailVerificationService.consumeOtpQuietly(email);
        }
    }

    /**
     * Loads the profile of the currently authenticated user.
     * Intentionally omits {@code @Transactional} so warm cache hits and single-flight
     * followers never borrow a HikariCP database connection.
     */
    public UserProfileResponse getMe() {
        UUID userId = securityContext.getCurrentUserId();
        return cacheAsideLoader.getOrLoad(
                CacheNamespaces.USER_PROFILE,
                userId.toString(),
                UserProfileResponse.class,
                cacheTtlProperties.userProfile(),
                () -> {
                    // A valid token for a deleted user: the token outlives the row by up to its TTL.
                    // Answered as 401 rather than 404, because the caller is effectively not signed in.
                    User user = userRepository.findById(userId)
                            .orElseThrow(() -> new UsernameNotFoundException("the signed-in user no longer exists"));
                    return UserProfileResponse.of(user);
                }
        );
    }

    /**
     * Updates the authenticated user's display name and bio while preserving their avatar URL.
     */
    @Transactional
    public UserProfileResponse updateMe(UpdateProfileRequest request) {
        UUID userId = securityContext.getCurrentUserId();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UsernameNotFoundException("the signed-in user no longer exists"));
        user.setUsername(request.username().trim());
        user.setBio(request.bio() != null && !request.bio().isBlank() ? request.bio().trim() : null);
        User saved = userRepository.saveAndFlush(user);
        cacheEvictor.evictAfterCommit(CacheNamespaces.USER_PROFILE, saved.getId().toString());
        eventPublisher.publishEvent(new UserProfileUpdatedEvent(saved.getId()));
        log.atInfo()
                .setMessage("user profile updated")
                .addKeyValue("userId", saved.getId())
                .log();
        return UserProfileResponse.of(saved);
    }

    /**
     * Permanently deletes the currently authenticated user's account after verifying
     * their password. Publishes {@link UserAccountDeletingEvent} inside the transaction
     * so owning modules can enforce invariants or cascade solo data, then publishes
     * {@link UserAccountDeletedEvent} for {@code AFTER_COMMIT} external cleanup.
     */
    @Transactional
    public void deleteMe(String currentPassword) {
        UUID userId = securityContext.getCurrentUserId();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UsernameNotFoundException("the signed-in user no longer exists"));
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPassword())) {
            throw new InvalidPasswordException("The password you entered is incorrect.");
        }

        // Capture fields before any clearAutomatically=true modifying query runs in listeners.
        String email = user.getEmail();
        String avatarUrl = user.getAvatarUrl();

        eventPublisher.publishEvent(new UserAccountDeletingEvent(userId, email));
        userRepository.deleteById(userId);
        userRepository.flush();
        cacheEvictor.evictAfterCommit(CacheNamespaces.USER_PROFILE, userId.toString());

        eventPublisher.publishEvent(new AuditEvent(
                "USER_DELETED",
                "USER",
                userId,
                userId,
                Map.of("email", email)
        ));
        eventPublisher.publishEvent(new UserAccountDeletedEvent(userId, email, avatarUrl));
        log.atInfo()
                .setMessage("user account deleted")
                .addKeyValue("userId", userId)
                .log();
    }

    /**
     * Revokes the refresh-token family associated with the current device's cookie.
     */
    public void logout(String rawRefreshToken) {
        logout(rawRefreshToken, null);
    }

    /**
     * Revokes the refresh-token family associated with the current device's cookie and,
     * when a valid access JWT is presented, immediately denylists its {@code jti}.
     */
    public void logout(String rawRefreshToken, String rawAccessToken) {
        refreshTokenService.logout(rawRefreshToken);
        if (rawAccessToken != null && !rawAccessToken.isBlank()) {
            jwtService.decodeQuietly(rawAccessToken)
                    .ifPresent(jwt -> revocationStore.revokeToken(jwt.getId(), jwt.getExpiresAt()));
        }
    }

    /**
     * Revokes all active refresh-token families and immediately invalidates all issued
     * access JWTs across every device for the current user.
     */
    public void logoutAll() {
        UUID userId = securityContext.getCurrentUserId();
        refreshTokenService.logoutAll(userId);
        revocationStore.revokeAllForUser(userId);
    }
}
