package com.example.demo.notifications.service;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.common.CursorCodec;
import com.example.demo.notifications.dto.InboxResponse;
import com.example.demo.notifications.dto.NotificationReplayResult;
import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.entity.Notification;
import com.example.demo.notifications.enums.NotificationType;
import com.example.demo.notifications.events.NotificationPushEvent;
import com.example.demo.notifications.exceptions.NotificationNotFoundException;
import com.example.demo.notifications.repository.NotificationRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class NotificationService {

    @Value("${app.pagination.notifications.default-size:20}")
    private int defaultPageSize = 20;

    @Value("${app.pagination.notifications.max-size:50}")
    private int maxPageSize = 50;

    @Value("${app.sse.replay-max-events:50}")
    private int replayMaxEvents = 50;

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final AppSecurityContext securityContext;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final Map<NotificationType, Counter> createdCounters;

    public NotificationService(NotificationRepository notificationRepository,
                               UserRepository userRepository,
                               AppSecurityContext securityContext,
                               ApplicationEventPublisher eventPublisher,
                               Clock clock,
                               MeterRegistry meterRegistry) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
        this.securityContext = securityContext;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
        this.createdCounters = new EnumMap<>(NotificationType.class);
        for (NotificationType type : NotificationType.values()) {
            this.createdCounters.put(type, Counter.builder("notifications.created")
                    .tag("type", type.name().toLowerCase(Locale.ROOT))
                    .description("Total in-app notifications created")
                    .register(meterRegistry));
        }
    }

    /**
     * Persists a notification inside the active transaction and emits a {@link NotificationPushEvent}
     * delivered over SSE strictly after commit. Self-notifications are suppressed.
     */
    @Transactional
    public NotificationResponse createAndPublish(UUID recipientId,
                                                 UUID actorId,
                                                 UUID projectId,
                                                 UUID taskId,
                                                 UUID commentId,
                                                 NotificationType type,
                                                 String title,
                                                 String body) {
        if (recipientId == null || recipientId.equals(actorId)) {
            return null;
        }
        User actor = actorId != null ? userRepository.findById(actorId).orElse(null) : null;
        return createAndPublish(recipientId, actor, projectId, taskId, commentId, type, title, body);
    }

    /**
     * Overload accepting an already-loaded {@link User} actor to avoid repeated lookups when
     * dispatching multiple notifications (e.g., multiple {@code @mentions}) in one action.
     */
    @Transactional
    public NotificationResponse createAndPublish(UUID recipientId,
                                                 User actor,
                                                 UUID projectId,
                                                 UUID taskId,
                                                 UUID commentId,
                                                 NotificationType type,
                                                 String title,
                                                 String body) {
        UUID actorId = actor != null ? actor.getId() : null;
        if (recipientId == null || recipientId.equals(actorId)) {
            return null;
        }
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .recipientId(recipientId)
                .actor(actor)
                .projectId(projectId)
                .taskId(taskId)
                .commentId(commentId)
                .type(type)
                .title(title)
                .body(body)
                .createdAt(clock.instant())
                .build());
        createdCounters.get(type).increment();
        NotificationResponse response = new NotificationResponse(
                saved.getId(),
                saved.getType(),
                saved.getTitle(),
                saved.getBody(),
                actorId,
                actor != null ? actor.getUsername() : null,
                saved.getProjectId(),
                saved.getTaskId(),
                saved.getCommentId(),
                false,
                null,
                saved.getCreatedAt()
        );
        eventPublisher.publishEvent(new NotificationPushEvent(recipientId, response));
        return response;
    }

    public InboxResponse getInbox() {
        return getInbox(null, null, false);
    }

    public InboxResponse getInbox(String cursor, Integer size, boolean unreadOnly) {
        UUID userId = securityContext.getCurrentUserId();
        CursorCodec.Cursor decoded = CursorCodec.decode(cursor);
        int max = Math.max(maxPageSize, 1);
        int def = Math.min(Math.max(defaultPageSize, 1), max);
        int safeSize = size == null ? def : Math.min(Math.max(size, 1), max);

        PageRequest pageable = PageRequest.of(0, safeSize + 1);
        List<Notification> fetched;
        if (unreadOnly) {
            fetched = decoded != null
                    ? notificationRepository.findUnreadInboxBefore(userId, decoded.createdAt(), decoded.id(), pageable)
                    : notificationRepository.findUnreadInbox(userId, pageable);
        } else {
            fetched = decoded != null
                    ? notificationRepository.findInboxBefore(userId, decoded.createdAt(), decoded.id(), pageable)
                    : notificationRepository.findInbox(userId, pageable);
        }

        boolean hasMore = fetched.size() > safeSize;
        List<Notification> items = hasMore ? fetched.subList(0, safeSize) : fetched;
        String nextCursor = hasMore && !items.isEmpty()
                ? CursorCodec.encode(items.getLast().getCreatedAt(), items.getLast().getId())
                : null;
        long unreadCount = notificationRepository.countByRecipientIdAndReadAtIsNullAndArchivedAtIsNull(userId);
        return new InboxResponse(
                NotificationResponse.of(items),
                unreadCount,
                safeSize,
                nextCursor,
                hasMore
        );
    }

    @Transactional
    public NotificationResponse markRead(UUID id) {
        Notification notification = loadOwned(id);
        if (notification.getReadAt() == null) {
            notification.setReadAt(clock.instant());
            notification = notificationRepository.saveAndFlush(notification);
        }
        return NotificationResponse.of(notification);
    }

    @Transactional
    public NotificationResponse markUnread(UUID id) {
        Notification notification = loadOwned(id);
        if (notification.getReadAt() != null) {
            notification.setReadAt(null);
            notification = notificationRepository.saveAndFlush(notification);
        }
        return NotificationResponse.of(notification);
    }

    @Transactional
    public int markAllRead() {
        UUID userId = securityContext.getCurrentUserId();
        return notificationRepository.markAllRead(userId, clock.instant());
    }

    @Transactional
    public void archive(UUID id) {
        Notification notification = loadOwned(id);
        notification.setArchivedAt(clock.instant());
        notificationRepository.saveAndFlush(notification);
    }

    public NotificationReplayResult getMissedSince(UUID userId, String rawLastEventId) {
        if (rawLastEventId == null || rawLastEventId.isBlank()) {
            return NotificationReplayResult.replay(List.of());
        }
        UUID anchorId;
        try {
            anchorId = UUID.fromString(rawLastEventId.trim());
        } catch (IllegalArgumentException ex) {
            return NotificationReplayResult.resync("invalid_last_event_id");
        }

        Optional<Notification> anchorOpt = notificationRepository.findByIdAndRecipientId(anchorId, userId);
        if (anchorOpt.isEmpty()) {
            return NotificationReplayResult.resync("unknown_last_event_id");
        }

        Notification anchor = anchorOpt.get();
        int max = Math.max(replayMaxEvents, 1);
        List<Notification> missed = notificationRepository.findMissedSince(
                userId,
                anchor.getCreatedAt(),
                anchor.getId(),
                PageRequest.of(0, max + 1)
        );
        if (missed.size() > max) {
            return NotificationReplayResult.resync("too_many_missed");
        }
        return NotificationReplayResult.replay(NotificationResponse.of(missed));
    }

    private Notification loadOwned(UUID id) {
        UUID userId = securityContext.getCurrentUserId();
        return notificationRepository.findByIdAndRecipientId(id, userId)
                .orElseThrow(() -> new NotificationNotFoundException(id));
    }
}
