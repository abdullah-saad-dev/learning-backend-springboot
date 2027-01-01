package com.example.demo.tasks;

import com.example.demo.tasks.dtos.CreateTaskRequest;
import com.example.demo.tasks.dtos.SetDoneRequest;
import com.example.demo.tasks.dtos.TaskResponse;
import com.example.demo.tasks.dtos.TaskSummaryResponse;
import com.example.demo.tasks.dtos.UpdateTaskRequest;
import com.example.demo.tasks.dtos.UpdateTaskStatusRequest;
import com.example.demo.tasks.entity.Task;
import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import com.example.demo.tasks.service.TaskService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;

import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.Objects;
import java.util.UUID;

@RestController
@RequestMapping("/api/tasks")
public class TaskController {
    private final TaskService service;

    public TaskController(TaskService service) {
        this.service = service;
    }

    @GetMapping
    public Page<TaskResponse> findAll(
            @RequestParam(name = "title", required = false) String title,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "done", required = false) Boolean done,
            @RequestParam(name = "projectId", required = false) UUID projectId,
            @RequestParam(name = "assigneeId", required = false) UUID assigneeId,
            @RequestParam(name = "status", required = false) TaskStatus status,
            @RequestParam(name = "priority", required = false) TaskPriority priority,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return service.search(title, done, projectId, assigneeId, status, priority, q, pageable).map(TaskResponse::of);
    }

    @GetMapping("/summary")
    public TaskSummaryResponse summary() {
        return service.summarize();
    }
    @GetMapping("/{id}")
    public ResponseEntity<TaskResponse> findById(@PathVariable("id") UUID id, WebRequest request) {
        TaskResponse response = TaskResponse.of(service.findById(id));
        String etag = "\"task-" + response.id() + "-v" + response.version()
                + "-" + Integer.toHexString(Objects.hashCode(response.assigneeUsername())) + "\"";
        CacheControl cacheControl = CacheControl.noCache().cachePrivate();
        if (request.checkNotModified(etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .cacheControl(cacheControl)
                    .eTag(etag)
                    .build();
        }
        return ResponseEntity.ok()
                .cacheControl(cacheControl)
                .eTag(etag)
                .body(response);
    }

    @PostMapping
    public ResponseEntity<TaskResponse> create(@Valid @RequestBody CreateTaskRequest r) {
        TaskResponse task = TaskResponse.of(service.create(r.projectId(), r.title(), r.details(), r.done(),
                r.dueDate(), r.assigneeId(), r.status(), r.priority()));
        return ResponseEntity.created(createUri(task.id())).body(task);
    }

    private URI createUri(UUID id) {
        return UriComponentsBuilder.fromPath("/api/tasks/{id}")
                .buildAndExpand(id)
                .encode()
                .toUri();
    }

    @PatchMapping("/{id}/done")
    public ResponseEntity<TaskResponse> setDone(@PathVariable("id") UUID id,
                                                @Valid @RequestBody SetDoneRequest r) {
        Task patchedTask = service.setDone(id, r.done(), r.version());
        TaskResponse taskResponse = TaskResponse.of(patchedTask);
        return ResponseEntity.ok(taskResponse);
    }

    @PatchMapping("/{id}/status")
    public ResponseEntity<TaskResponse> updateStatus(@PathVariable("id") UUID id,
                                                     @Valid @RequestBody UpdateTaskStatusRequest r) {
        Task patchedTask = service.updateStatus(id, r);
        return ResponseEntity.ok(TaskResponse.of(patchedTask));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") UUID id,
                                       @RequestParam("version") long version) {
        service.delete(id, version);
        return ResponseEntity.noContent().build();
    }

    @PutMapping({"/{id}"})
    public ResponseEntity<TaskResponse> updateTask(@PathVariable("id") UUID id,
                                                   @Valid @RequestBody UpdateTaskRequest r) {
        Task updatedTask = service.update(id, r);
        TaskResponse taskResponse = TaskResponse.of(updatedTask);
        return ResponseEntity.ok(taskResponse);
    }
}
