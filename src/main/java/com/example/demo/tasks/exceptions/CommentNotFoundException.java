package com.example.demo.tasks.exceptions;

import java.util.UUID;

public class CommentNotFoundException extends RuntimeException {
    public CommentNotFoundException(UUID id) {
        super("no comment with id " + id);
    }
}
