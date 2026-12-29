package com.example.demo.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface ProcessedOutboxEventRepository extends JpaRepository<ProcessedOutboxEvent, UUID> {

    @Modifying
    @Query(value = """
        INSERT INTO processed_outbox_events (event_id, processed_at)
        VALUES (:eventId, :processedAt)
        ON CONFLICT (event_id) DO NOTHING
    """, nativeQuery = true)
    int insertIgnore(@Param("eventId") UUID eventId, @Param("processedAt") Instant processedAt);

    @Modifying(clearAutomatically = true)
    @Query("delete from ProcessedOutboxEvent e where e.processedAt < :cutoff")
    int deleteByProcessedAtBefore(@Param("cutoff") Instant cutoff);
}
