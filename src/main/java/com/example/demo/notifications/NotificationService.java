package com.example.demo.notifications;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class NotificationService {

    private static final int INBOX_LIMIT = 50;

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;
    private final AppSecurityContext securityContext;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public NotificationService(NotificationRepository notificationRepository,
                               UserRepository userRepository,
                               AppSecurityContext securityContext,
                               ApplicationEventPublisher eventPublisher,
                               Clock clock) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
        this.securityContext = securityContext;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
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
        NotificationResponse response = new NotificationResponse(
                saved.getId(),
                saved.getType(),
                saved.getTitle(),
                saved.getBody(),
                actor != null ? actor.getId() : null,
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
        UUID userId = securityContext.getCurrentUserId();
        List<NotificationResponse> items = NotificationResponse.of(
                notificationRepository.findInbox(userId, PageRequest.of(0, INBOX_LIMIT)));
        long unreadCount = notificationRepository.countByRecipientIdAndReadAtIsNullAndArchivedAtIsNull(userId);
        return new InboxResponse(items, unreadCount);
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

    private Notification loadOwned(UUID id) {
        UUID userId = securityContext.getCurrentUserId();
        return notificationRepository.findByIdAndRecipientId(id, userId)
                .orElseThrow(() -> new NotificationNotFoundException(id));
    }
}
