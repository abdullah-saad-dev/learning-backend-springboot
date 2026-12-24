package com.example.demo.notifications;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.recipientId = :recipientId
          and n.archivedAt is null
        order by n.createdAt desc
    """)
    List<Notification> findInbox(@Param("recipientId") UUID recipientId, Pageable pageable);

    long countByRecipientIdAndReadAtIsNullAndArchivedAtIsNull(UUID recipientId);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.id = :id
          and n.recipientId = :recipientId
          and n.archivedAt is null
    """)
    Optional<Notification> findByIdAndRecipientId(@Param("id") UUID id, @Param("recipientId") UUID recipientId);

    @Modifying(clearAutomatically = true)
    @Query("""
        update Notification n
           set n.readAt = :now
         where n.recipientId = :recipientId
           and n.readAt is null
           and n.archivedAt is null
    """)
    int markAllRead(@Param("recipientId") UUID recipientId, @Param("now") Instant now);
}
