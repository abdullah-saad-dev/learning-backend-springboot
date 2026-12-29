package com.example.demo.auth.revocation;

import com.example.demo.auth.events.UserAccountDeletedEvent;
import com.example.demo.auth.revocation.port.AccessTokenRevocationStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Immediately invalidates all issued access JWTs for a permanently deleted account
 * after the deletion transaction commits.
 */
@Slf4j
@Component
public class AccountDeletionRevocationListener {

    private final AccessTokenRevocationStore revocationStore;

    public AccountDeletionRevocationListener(AccessTokenRevocationStore revocationStore) {
        this.revocationStore = revocationStore;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onUserAccountDeleted(UserAccountDeletedEvent event) {
        revocationStore.revokeAllForUser(event.userId());
        log.atDebug()
                .setMessage("revoked access tokens for deleted account")
                .addKeyValue("userId", event.userId())
                .log();
    }
}
