package com.example.demo.auth.service;

import com.example.demo.auth.entity.EmailVerificationOtp;
import com.example.demo.auth.exceptions.DuplicateEmailsException;
import com.example.demo.auth.exceptions.InvalidOtpException;
import com.example.demo.auth.repository.EmailVerificationOtpRepository;
import com.example.demo.auth.repository.UserRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Manages 6-digit email verification One-Time Passwords (OTPs) for user registration.
 * <p>
 * Raw OTP values are never persisted in plaintext; only their SHA-256 hex digests are stored
 * in {@code email_verification_otps}, and verification compares digests in constant time via
 * {@link MessageDigest#isEqual(byte[], byte[])}.
 */
@Slf4j
@Service
public class MailVerificationService {

    private final EmailVerificationOtpRepository otpRepository;
    private final UserRepository userRepository;
    private final JavaMailSender mailSender;
    private final Clock clock;
    private final SecureRandom secureRandom;
    private final Duration otpTtl;
    private final String mailFrom;
    private final Counter otpSentCounter;
    private final Counter otpSendFailuresCounter;

    public MailVerificationService(
            EmailVerificationOtpRepository otpRepository,
            UserRepository userRepository,
            JavaMailSender mailSender,
            Clock clock,
            MeterRegistry meterRegistry,
            @Value("${app.otp.ttl:5m}") Duration otpTtl,
            @Value("${app.mail.from:no-reply@managable.local}") String mailFrom) {
        this.otpRepository = otpRepository;
        this.userRepository = userRepository;
        this.mailSender = mailSender;
        this.clock = clock;
        this.otpTtl = otpTtl;
        this.mailFrom = mailFrom;
        this.secureRandom = new SecureRandom();
        this.otpSentCounter = Counter.builder("auth.otp.sent")
                .description("Synchronous signup OTP verification emails sent successfully")
                .register(meterRegistry);
        this.otpSendFailuresCounter = Counter.builder("auth.otp.send.failures")
                .description("Synchronous signup OTP verification emails that failed SMTP delivery")
                .register(meterRegistry);
    }

    /**
     * Generates a 6-digit OTP for a prospective signup email, persists its SHA-256 hash,
     * and dispatches the verification email over SMTP via {@link JavaMailSender}.
     */
    @Transactional
    public String sendOtp(String email) {
        if (userRepository.findByEmail(email).isPresent()) {
            throw new DuplicateEmailsException("this email is already registered", email);
        }

        String otp = String.format("%06d", secureRandom.nextInt(1_000_000));
        String otpHash = hashOtp(otp);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(otpTtl);

        EmailVerificationOtp entity = otpRepository.findByEmail(email)
                .orElseGet(() -> EmailVerificationOtp.builder()
                        .email(email)
                        .build());

        entity.setOtpHash(otpHash);
        entity.setExpiresAt(expiresAt);
        entity.setVerified(false);
        entity.setCreatedAt(now);
        otpRepository.saveAndFlush(entity);

        deliverOtpEmail(email, otp, expiresAt);

        return otp;
    }

    /**
     * Composes and sends the verification email containing the 6-digit OTP and its TTL.
     */
    private void deliverOtpEmail(String email, String otp, Instant expiresAt) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mailFrom);
        message.setTo(email);
        message.setSubject("Your Managable verification code");
        message.setText("""
                Your 6-digit verification code is: %s

                This code expires in %d minutes.
                If you did not request this code, you can safely ignore this email.
                """.formatted(otp, otpTtl.toMinutes()));
        try {
            mailSender.send(message);
            otpSentCounter.increment();
        } catch (RuntimeException ex) {
            otpSendFailuresCounter.increment();
            throw ex;
        }

        log.atInfo()
                .setMessage("verification otp email sent")
                .addKeyValue("email", email)
                .addKeyValue("expiresAt", expiresAt)
                .log();
    }

    /**
     * Validates a candidate 6-digit OTP against the stored hash and expiration timestamp,
     * marking the record as verified when it matches.
     */
    @Transactional
    public void verifyOtp(String email, String otp) {
        Instant now = clock.instant();
        EmailVerificationOtp entity = otpRepository.findByEmail(email)
                .orElseThrow(() -> new InvalidOtpException("Invalid or expired verification code"));

        if (!entity.getExpiresAt().isAfter(now)) {
            throw new InvalidOtpException("Verification code has expired. Please request a new code.");
        }

        String candidateHash = hashOtp(otp);
        boolean matches = MessageDigest.isEqual(
                candidateHash.getBytes(StandardCharsets.UTF_8),
                entity.getOtpHash().getBytes(StandardCharsets.UTF_8));

        if (!matches) {
            throw new InvalidOtpException("Invalid verification code. Please check the 6-digit code and try again.");
        }

        entity.setVerified(true);
        otpRepository.saveAndFlush(entity);

        log.atInfo()
                .setMessage("email otp verified")
                .addKeyValue("email", email)
                .log();
    }

    /**
     * Verifies and consumes an OTP during signup when an OTP is supplied or a pending
     * verification record exists for the email.
     */
    @Transactional
    public void verifyAndConsumeOnSignup(String email, String otp) {
        var existingOtp = otpRepository.findByEmail(email);
        if (otp != null && !otp.isBlank()) {
            verifyOtp(email, otp);
            otpRepository.deleteByEmail(email);
            return;
        }
        if (existingOtp.isPresent()) {
            EmailVerificationOtp entity = existingOtp.get();
            if (!Boolean.TRUE.equals(entity.getVerified()) || !entity.getExpiresAt().isAfter(clock.instant())) {
                throw new InvalidOtpException("Please verify the 6-digit code sent to your email before completing signup.");
            }
            otpRepository.delete(entity);
        }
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
