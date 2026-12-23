package com.example.demo.tasks.entity;

import com.example.demo.auth.entity.User;
import com.example.demo.project.Project;
import com.example.demo.tasks.enums.TaskPriority;
import com.example.demo.tasks.enums.TaskStatus;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@NoArgsConstructor
@AllArgsConstructor
// toBuilder gives "copy this task with one field changed", which is how every edit and every
// defensive copy in the layers above is expressed.
@Builder(toBuilder = true)
// Deliberately not @Data: that would derive equals/hashCode from every mutable field, so a
// task's hash would change the moment Hibernate assigned its id on persist - silently losing
// it from any HashSet holding it. Identity is the id and nothing else (see below).
@Getter
@Setter
@ToString
@Entity
@Table(name = "tasks")
public class Task {
    // Boxed so an unsaved task has a null id rather than 0, which is indistinguishable from a
    // real id and makes "has this been persisted yet?" unanswerable.
    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    @Column(name = "id")
    private UUID id;

    @Column(name = "title")
    private String title;

    @Column(name = "details")
    private String details;

    @Column(name = "created_at")
    private Instant createdAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name ="project_id", nullable = false)
    @ToString.Exclude
    private Project project;

    @Column(name = "done")
    private boolean done;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private TaskStatus status = TaskStatus.TODO;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 16)
    private TaskPriority priority = TaskPriority.NONE;

    @Column(name = "task_number", nullable = false)
    private int taskNumber;

    // Optional deadline; null means "no due date", not "due today".
    @Column(name = "due_date")
    private LocalDate dueDate;

    @Version
    @Column(name = "version")
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assignee_id")
    @ToString.Exclude
    private User assignee;

    public String getTaskKey() {
        if (taskNumber <= 0 || project == null || project.getKeyPrefix() == null) {
            return null;
        }
        return project.getKeyPrefix() + "-" + taskNumber;
    }
}
