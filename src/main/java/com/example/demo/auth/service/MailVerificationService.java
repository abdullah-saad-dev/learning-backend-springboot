package com.example.demo.auth.service;

import com.example.demo.auth.exceptions.DuplicateEmailsException;
import com.example.demo.auth.exceptions.InvalidOtpException;
import com.example.demo.auth.exceptions.OtpStorageUnavailableException;
import com.example.demo.auth.otp.OtpMetrics;
import com.example.demo.auth.otp.port.OtpRecord;
import com.example.demo.auth.otp.port.OtpStore;
import com.example.demo.auth.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Manages 6-digit email verification One-Time Passwords (OTPs) for user registration
 * behind the provider-agnostic {@link OtpStore} port.
 * <p>
 * Raw OTP values are never persisted in plaintext; only their SHA-256 hex digests are stored,
 * verification compares digests in constant time via {@link MessageDigest#isEqual(byte[], byte[])},
 * and each code is invalidated after {@code app.otp.max-attempts} failed guesses.
 */
@Slf4j
@Service
public class MailVerificationService {

    private final OtpStore otpStore;
    private final UserRepository userRepository;
    private final JavaMailSender mailSender;
    private final Clock clock;
    private final OtpMetrics otpMetrics;
    private final SecureRandom secureRandom;
    private final Duration otpTtl;
    private final int maxAttempts;
    private final String mailFrom;

    public MailVerificationService(
            OtpStore otpStore,
            UserRepository userRepository,
            JavaMailSender mailSender,
            Clock clock,
            OtpMetrics otpMetrics,
            @Value("${app.otp.ttl:5m}") Duration otpTtl,
            @Value("${app.otp.max-attempts:5}") int maxAttempts,
            @Value("${app.mail.from:no-reply@managable.local}") String mailFrom) {
        this.otpStore = otpStore;
        this.userRepository = userRepository;
        this.mailSender = mailSender;
        this.clock = clock;
        this.otpMetrics = otpMetrics;
        this.otpTtl = otpTtl;
        this.maxAttempts = Math.max(maxAttempts, 1);
        this.mailFrom = mailFrom;
        this.secureRandom = new SecureRandom();
    }

    /**
     * Generates a 6-digit OTP for a prospective signup email, stores its SHA-256 hash in
     * {@link OtpStore} with native TTL expiry, and dispatches the verification email over SMTP.
     * Performs a compensating delete if SMTP delivery throws so no orphaned OTP remains.
     */
    public String sendOtp(String email) {
        String normalized = normalizeEmail(email);
        if (userRepository.findByEmail(normalized).isPresent()) {
            throw new DuplicateEmailsException("this email is already registered", normalized);
        }

        String otp = String.format("%06d", secureRandom.nextInt(1_000_000));
        String otpHash = hashOtp(otp);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(otpTtl);

        OtpRecord record = new OtpRecord(otpHash, expiresAt, false, 0, now);
        otpStore.save(normalized, record, otpTtl);

        try {
            deliverOtpEmail(normalized, otp, expiresAt);
        } catch (RuntimeException ex) {
            deleteQuietly(normalized);
            throw ex;
        }

        return otp;
    }

    /**
     * Composes and sends the verification email containing the 6-digit OTP and its TTL.
     */
    private void deliverOtpEmail(String normalizedEmail, String otp, Instant expiresAt) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mailFrom);
        message.setTo(normalizedEmail);
        message.setSubject("Your Managable verification code");
        message.setText("""
                Your 6-digit verification code is: %s

                This code expires in %d minutes.
                If you did not request this code, you can safely ignore this email.
                """.formatted(otp, otpTtl.toMinutes()));
        try {
            mailSender.send(message);
            otpMetrics.recordSent();
        } catch (RuntimeException ex) {
            otpMetrics.recordSendFailure();
            throw ex;
        }

        log.atInfo()
                .setMessage("verification otp email sent")
                .addKeyValue("email", normalizedEmail)
                .addKeyValue("expiresAt", expiresAt)
                .log();
    }

    /**
     * Validates a candidate 6-digit OTP against the stored hash, expiration timestamp,
     * and remaining attempt budget, marking the record as verified when it matches.
     */
    public void verifyOtp(String email, String otp) {
        String normalized = normalizeEmail(email);
        OtpRecord record = otpStore.findByEmail(normalized)
                .orElseThrow(() -> {
                    otpMetrics.recordInvalid();
                    return new InvalidOtpException("Invalid or expired verification code");
                });

        Instant now = clock.instant();
        if (!record.expiresAt().isAfter(now)) {
            otpStore.deleteByEmail(normalized);
            otpMetrics.recordInvalid();
            throw new InvalidOtpException("Verification code has expired. Please request a new code.");
        }

        String candidateHash = hashOtp(otp);
        boolean matches = MessageDigest.isEqual(
                candidateHash.getBytes(StandardCharsets.UTF_8),
                record.otpHash().getBytes(StandardCharsets.UTF_8));

        if (!matches) {
            int nextAttempts = record.failedAttempts() + 1;
            otpMetrics.recordInvalid();
            if (nextAttempts >= maxAttempts) {
                otpStore.deleteByEmail(normalized);
                otpMetrics.recordLockout();
                log.atWarn()
                        .setMessage("email otp invalidated after max failed attempts")
                        .addKeyValue("email", normalized)
                        .addKeyValue("attempts", nextAttempts)
                        .log();
                throw new InvalidOtpException("Too many failed attempts. Please request a new verification code.");
            }
            Duration remaining = Duration.between(now, record.expiresAt());
            otpStore.save(normalized, record.withFailedAttempts(nextAttempts), remaining);
            throw new InvalidOtpException("Invalid verification code. Please check the 6-digit code and try again.");
        }

        Duration remaining = Duration.between(now, record.expiresAt());
        otpStore.save(normalized, record.asVerified(), remaining);
        otpMetrics.recordVerified();

        log.atInfo()
                .setMessage("email otp verified")
                .addKeyValue("email", normalized)
                .log();
    }

    /**
     * Checks signup OTP preconditions before creating the user record. Returns {@code true}
     * when a pending OTP record exists and should be consumed after persistence succeeds.
     */
    public boolean verifyForSignup(String email, String otp) {
        String normalized = normalizeEmail(email);
        if (otp != null && !otp.isBlank()) {
            verifyOtp(normalized, otp);
            return true;
        }
        Optional<OtpRecord> existing = otpStore.findByEmail(normalized);
        if (existing.isEmpty()) {
            return false;
        }
        OtpRecord record = existing.get();
        if (!record.verified() || !record.expiresAt().isAfter(clock.instant())) {
            throw new InvalidOtpException("Please verify the 6-digit code sent to your email before completing signup.");
        }
        return true;
    }

    /**
     * Best-effort deletion of a pending OTP after signup or compensating rollback.
     */
    public void consumeOtpQuietly(String email) {
        deleteQuietly(normalizeEmail(email));
    }

    /**
     * Verifies and consumes an OTP during signup when an OTP is supplied or a pending
     * verification record exists for the email.
     */
    public void verifyAndConsumeOnSignup(String email, String otp) {
        if (verifyForSignup(email, otp)) {
            consumeOtpQuietly(email);
        }
    }

    private void deleteQuietly(String normalizedEmail) {
        try {
            otpStore.deleteByEmail(normalizedEmail);
        } catch (OtpStorageUnavailableException ex) {
            log.atWarn()
                    .setMessage("best-effort OTP cleanup failed; TTL will expire it automatically")
                    .addKeyValue("email", normalizedEmail)
                    .setCause(ex)
                    .log();
        }
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Computes the lowercase hex-encoded SHA-256 digest of a raw OTP string.
     */
    private static String hashOtp(String rawOtp) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(rawOtp.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
