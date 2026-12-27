package com.example.demo.tasks;

import com.example.demo.tasks.dtos.CommentPageResponse;
import com.example.demo.tasks.dtos.CreateCommentRequest;
import com.example.demo.tasks.dtos.TaskCommentResponse;
import com.example.demo.tasks.dtos.UpdateCommentRequest;
import com.example.demo.tasks.service.TaskCommentService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.UUID;

@RestController
@RequestMapping("/api/tasks/{taskId}/comments")
public class TaskCommentController {

    private final TaskCommentService commentService;

    public TaskCommentController(TaskCommentService commentService) {
        this.commentService = commentService;
    }

    @GetMapping
    public CommentPageResponse list(
            @PathVariable("taskId") UUID taskId,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String q) {
        return commentService.listPage(taskId, cursor, size, q);
    }

    @PostMapping
    public ResponseEntity<TaskCommentResponse> create(@PathVariable("taskId") UUID taskId,
                                                      @Valid @RequestBody CreateCommentRequest r) {
        TaskCommentResponse created = TaskCommentResponse.of(commentService.create(taskId, r.body()));
        URI location = UriComponentsBuilder.fromPath("/api/tasks/{taskId}/comments/{commentId}")
                .buildAndExpand(taskId, created.id())
                .encode()
                .toUri();
        return ResponseEntity.created(location).body(created);
    }

    @PutMapping("/{commentId}")
    public TaskCommentResponse update(@PathVariable("taskId") UUID taskId,
                                      @PathVariable("commentId") UUID commentId,
                                      @Valid @RequestBody UpdateCommentRequest r) {
        return TaskCommentResponse.of(commentService.update(taskId, commentId, r.body()));
    }

    @DeleteMapping("/{commentId}")
    public ResponseEntity<Void> delete(@PathVariable("taskId") UUID taskId,
                                       @PathVariable("commentId") UUID commentId) {
        commentService.delete(taskId, commentId);
        return ResponseEntity.noContent().build();
    }
}
