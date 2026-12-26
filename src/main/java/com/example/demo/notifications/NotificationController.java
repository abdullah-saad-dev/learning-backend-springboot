package com.example.demo.notifications;

import com.example.demo.auth.AppSecurityContext;
import com.example.demo.notifications.dto.InboxResponse;
import com.example.demo.notifications.dto.NotificationReplayResult;
import com.example.demo.notifications.dto.NotificationResponse;
import com.example.demo.notifications.service.NotificationService;
import com.example.demo.notifications.service.NotificationSseBroker;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NotificationService notificationService;
    private final NotificationSseBroker sseBroker;
    private final AppSecurityContext securityContext;

    public NotificationController(NotificationService notificationService,
                                  NotificationSseBroker sseBroker,
                                  AppSecurityContext securityContext) {
        this.notificationService = notificationService;
        this.sseBroker = sseBroker;
        this.securityContext = securityContext;
    }

    @GetMapping
    public InboxResponse getInbox(
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "unreadOnly", defaultValue = "false") boolean unreadOnly) {
        return notificationService.getInbox(cursor, size, unreadOnly);
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId,
            HttpServletResponse response) {
        // Prevent reverse proxies (e.g., Nginx) from buffering Server-Sent Events.
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        UUID userId = securityContext.getCurrentUserId();
        SseEmitter emitter = sseBroker.subscribe(userId);
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                NotificationReplayResult replay = notificationService.getMissedSince(userId, lastEventId);
                sseBroker.deliverReplay(userId, emitter, replay);
            } catch (RuntimeException ex) {
                sseBroker.remove(userId, emitter);
                throw ex;
            }
        }
        return emitter;
    }

    @PatchMapping("/{id}/read")
    public NotificationResponse markRead(@PathVariable("id") UUID id) {
        return notificationService.markRead(id);
    }

    @PatchMapping("/{id}/unread")
    public NotificationResponse markUnread(@PathVariable("id") UUID id) {
        return notificationService.markUnread(id);
    }

    @PostMapping("/read-all")
    public ResponseEntity<Void> markAllRead() {
        notificationService.markAllRead();
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> archive(@PathVariable("id") UUID id) {
        notificationService.archive(id);
        return ResponseEntity.noContent().build();
    }
}
