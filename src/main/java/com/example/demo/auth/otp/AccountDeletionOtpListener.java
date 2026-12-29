package com.example.demo.auth.otp;

import com.example.demo.auth.events.UserAccountDeletedEvent;
import com.example.demo.auth.exceptions.OtpStorageUnavailableException;
import com.example.demo.auth.otp.port.OtpStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Locale;

/**
 * Best-effort {@code AFTER_COMMIT} cleanup of any pending signup OTP when a user account
 * is permanently deleted. Swallows {@link OtpStorageUnavailableException} so a degraded
 * OTP store never blocks account deletion.
 */
@Slf4j
@Component
public class AccountDeletionOtpListener {

    private final OtpStore otpStore;

    public AccountDeletionOtpListener(OtpStore otpStore) {
        this.otpStore = otpStore;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        if (event.email() == null || event.email().isBlank()) {
            return;
        }
        String normalized = event.email().trim().toLowerCase(Locale.ROOT);
        try {
            otpStore.deleteByEmail(normalized);
        } catch (OtpStorageUnavailableException ex) {
            log.atWarn()
                    .setMessage("best-effort OTP cleanup after account deletion failed")
                    .addKeyValue("userId", event.userId())
                    .setCause(ex)
                    .log();
        }
    }
}
