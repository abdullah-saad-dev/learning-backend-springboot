package com.example.demo.tasks;

import com.example.demo.tasks.dtos.CommentSearchPageResponse;
import com.example.demo.tasks.service.TaskCommentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/comments")
public class CommentSearchController {

    private final TaskCommentService commentService;

    public CommentSearchController(TaskCommentService commentService) {
        this.commentService = commentService;
    }

    @GetMapping("/search")
    public CommentSearchPageResponse search(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "size", required = false) Integer size) {
        return commentService.searchGlobal(q, projectId, size);
    }
}
