package com.example.demo.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @Query(value = """
        SELECT * FROM outbox_events
        WHERE status = 'PENDING'
          AND next_attempt_at <= :now
        ORDER BY next_attempt_at ASC, id ASC
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
    """, nativeQuery = true)
    List<OutboxEvent> claimDueBatch(@Param("now") Instant now, @Param("batchSize") int batchSize);

    @Query(value = """
        SELECT * FROM outbox_events
        WHERE id = :id
          AND status = 'PENDING'
          AND next_attempt_at <= :now
        FOR UPDATE SKIP LOCKED
    """, nativeQuery = true)
    Optional<OutboxEvent> claimById(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying(clearAutomatically = true)
    @Query("""
        update OutboxEvent e
           set e.status = com.example.demo.outbox.OutboxStatus.PENDING
         where e.status = com.example.demo.outbox.OutboxStatus.PROCESSING
           and e.nextAttemptAt <= :now
    """)
    int recoverExpiredProcessing(@Param("now") Instant now);

    @Modifying(clearAutomatically = true)
    @Query("""
        delete from OutboxEvent e
         where e.status = :status
           and e.processedAt < :cutoff
    """)
    int deleteByStatusAndProcessedAtBefore(@Param("status") OutboxStatus status,
                                           @Param("cutoff") Instant cutoff);
}
