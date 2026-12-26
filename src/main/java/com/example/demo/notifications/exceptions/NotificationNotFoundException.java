package com.example.demo.notifications.exceptions;

import java.util.UUID;

public class NotificationNotFoundException extends RuntimeException {
    public NotificationNotFoundException(UUID id) {
        super("no notification with id " + id);
    }
}
