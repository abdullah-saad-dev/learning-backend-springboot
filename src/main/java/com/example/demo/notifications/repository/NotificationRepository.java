package com.example.demo.notifications.repository;

import com.example.demo.notifications.entity.Notification;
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
        order by n.createdAt desc, n.id desc
    """)
    List<Notification> findInbox(@Param("recipientId") UUID recipientId, Pageable pageable);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.recipientId = :recipientId
          and n.archivedAt is null
          and (n.createdAt < :cursorCreatedAt
               or (n.createdAt = :cursorCreatedAt and n.id < :cursorId))
        order by n.createdAt desc, n.id desc
    """)
    List<Notification> findInboxBefore(@Param("recipientId") UUID recipientId,
                                       @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                       @Param("cursorId") UUID cursorId,
                                       Pageable pageable);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.recipientId = :recipientId
          and n.archivedAt is null
          and n.readAt is null
        order by n.createdAt desc, n.id desc
    """)
    List<Notification> findUnreadInbox(@Param("recipientId") UUID recipientId, Pageable pageable);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.recipientId = :recipientId
          and n.archivedAt is null
          and n.readAt is null
          and (n.createdAt < :cursorCreatedAt
               or (n.createdAt = :cursorCreatedAt and n.id < :cursorId))
        order by n.createdAt desc, n.id desc
    """)
    List<Notification> findUnreadInboxBefore(@Param("recipientId") UUID recipientId,
                                             @Param("cursorCreatedAt") Instant cursorCreatedAt,
                                             @Param("cursorId") UUID cursorId,
                                             Pageable pageable);

    long countByRecipientIdAndReadAtIsNullAndArchivedAtIsNull(UUID recipientId);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.id = :id
          and n.recipientId = :recipientId
          and n.archivedAt is null
    """)
    Optional<Notification> findByIdAndRecipientId(@Param("id") UUID id, @Param("recipientId") UUID recipientId);

    @Query("""
        select n from Notification n
        left join fetch n.actor
        where n.recipientId = :recipientId
          and n.archivedAt is null
          and (n.createdAt > :sinceCreatedAt
               or (n.createdAt = :sinceCreatedAt and n.id > :sinceId))
        order by n.createdAt asc, n.id asc
    """)
    List<Notification> findMissedSince(@Param("recipientId") UUID recipientId,
                                       @Param("sinceCreatedAt") Instant sinceCreatedAt,
                                       @Param("sinceId") UUID sinceId,
                                       Pageable pageable);

    @Modifying(clearAutomatically = true)
    @Query("""
        update Notification n
           set n.readAt = :now
         where n.recipientId = :recipientId
           and n.readAt is null
           and n.archivedAt is null
    """)
    int markAllRead(@Param("recipientId") UUID recipientId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true)
    @Query("""
        delete from Notification n
         where n.archivedAt is not null
           and n.archivedAt < :cutoff
    """)
    int deleteArchivedBefore(@Param("cutoff") Instant cutoff);
}
