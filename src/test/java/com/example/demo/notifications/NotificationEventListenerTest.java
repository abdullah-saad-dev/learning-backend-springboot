package com.example.demo.notifications;

import com.example.demo.PostgresTestContainer;
import com.example.demo.audit.AuditEvent;
import com.example.demo.auth.entity.User;
import com.example.demo.auth.enums.Role;
import com.example.demo.auth.repository.UserRepository;
import com.example.demo.notifications.service.NotificationEventListener;
import com.example.demo.outbox.OutboxEvent;
import com.example.demo.outbox.OutboxEventRepository;
import com.example.demo.outbox.OutboxStatus;
import com.example.demo.project.Project;
import com.example.demo.project.ProjectRepository;
import com.example.demo.project.enums.ProjectPriority;
import com.example.demo.project.enums.ProjectStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.outbox.relay-enabled=false")
@Import(PostgresTestContainer.class)
class NotificationEventListenerTest {

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ProjectRepository projectRepository;
    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private Clock clock;
    @Autowired
    private JdbcTemplate jdbc;

    private NotificationEventListener listener;
    private User alice;
    private User bob;
    private Project project;

    @BeforeEach
    void setUp() {
        jdbc.execute("truncate table outbox_events, projects, users cascade");
        MDC.clear();

        listener = new NotificationEventListener(
                userRepository,
                projectRepository,
                outboxEventRepository,
                event -> { },
                clock
        );

        alice = userRepository.save(User.builder()
                .username("alice")
                .email("alice@example.com")
                .password("{noop}secret")
                .role(Role.USER)
                .enabled(true)
                .createdAt(Instant.now())
                .build());

        bob = userRepository.save(User.builder()
                .username("bob")
                .email("bob@example.com")
                .password("{noop}secret")
                .role(Role.USER)
                .enabled(true)
                .createdAt(Instant.now())
                .build());

        project = projectRepository.save(Project.builder()
                .name("Platform Rewrite")
                .description("Core platform migration")
                .status(ProjectStatus.IN_PROGRESS)
                .priority(ProjectPriority.HIGH)
                .startDate(LocalDate.now())
                .dueDate(LocalDate.now().plusDays(14))
                .createdAt(Instant.now())
                .build());
    }

    @Test
    void taskAssignedEventEnqueuesOutboxEmailWithRequestId() {
        UUID taskId = UUID.randomUUID();
        MDC.put("requestId", "req-test-123");
        try {
            listener.onAuditEvent(new AuditEvent(
                    "TASK_CREATED",
                    "TASK",
                    taskId,
                    alice.getId(),
                    Map.of(
                            "projectId", project.getId().toString(),
                            "title", "Implement outbox notifications",
                            "assigneeId", alice.getId().toString(),
                            "dueDate", "2026-11-15"
                    )
            ));
        } finally {
            MDC.clear();
        }

        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(1);
        OutboxEvent event = events.getFirst();
        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(event.getAttempts()).isZero();
        assertThat(event.getAggregateType()).isEqualTo("TASK");
        assertThat(event.getAggregateId()).isEqualTo(taskId);
        assertThat(event.getEventType()).isEqualTo("EMAIL_NOTIFICATION");
        assertThat(event.getRequestId()).isEqualTo("req-test-123");
        assertThat(event.getPayload())
                .containsEntry("to", "alice@example.com")
                .containsEntry("notificationType", "task_assigned");
        assertThat(event.getPayload().get("subject").toString())
                .contains("Implement outbox notifications");
        assertThat(event.getPayload().get("body").toString())
                .contains("Platform Rewrite")
                .contains("2026-11-15");
    }

    @Test
    void taskUpdateWithUnchangedAssigneeDoesNotEnqueueDuplicateEmail() {
        listener.onAuditEvent(new AuditEvent(
                "TASK_UPDATED",
                "TASK",
                UUID.randomUUID(),
                alice.getId(),
                Map.of(
                        "projectId", project.getId().toString(),
                        "title", "Edited title only",
                        "assigneeId", alice.getId().toString(),
                        "previousAssigneeId", alice.getId().toString()
                )
        ));

        assertThat(outboxEventRepository.findAll()).isEmpty();
    }

    @Test
    void projectCreatedEnqueuesOneOutboxRowPerManager() {
        listener.onAuditEvent(new AuditEvent(
                "PROJECT_CREATED",
                "PROJECT",
                project.getId(),
                alice.getId(),
                Map.of(
                        "name", project.getName(),
                        "managerIds", List.of(alice.getId().toString(), bob.getId().toString())
                )
        ));

        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(2);
        assertThat(events)
                .extracting(e -> e.getPayload().get("to"))
                .containsExactlyInAnyOrder("alice@example.com", "bob@example.com");
    }

    @Test
    void projectManagerAddedOrPromotedEnqueuesEmailWhileMemberDoesNot() {
        listener.onAuditEvent(new AuditEvent(
                "MEMBER_ADDED",
                "PROJECT",
                project.getId(),
                alice.getId(),
                Map.of(
                        "memberId", alice.getId().toString(),
                        "username", alice.getUsername(),
                        "role", "MEMBER"
                )
        ));
        assertThat(outboxEventRepository.findAll()).isEmpty();

        listener.onAuditEvent(new AuditEvent(
                "MEMBER_ADDED",
                "PROJECT",
                project.getId(),
                alice.getId(),
                Map.of(
                        "memberId", alice.getId().toString(),
                        "username", alice.getUsername(),
                        "role", "MANAGER"
                )
        ));
        List<OutboxEvent> afterAdd = outboxEventRepository.findAll();
        assertThat(afterAdd).hasSize(1);
        assertThat(afterAdd.getFirst().getPayload())
                .containsEntry("to", "alice@example.com")
                .containsEntry("notificationType", "project_manager_assigned");

        // Role change from MANAGER -> MANAGER does not enqueue duplicate
        listener.onAuditEvent(new AuditEvent(
                "MEMBER_ROLE_CHANGED",
                "PROJECT",
                project.getId(),
                alice.getId(),
                Map.of(
                        "memberId", alice.getId().toString(),
                        "role", "MANAGER",
                        "previousRole", "MANAGER"
                )
        ));
        assertThat(outboxEventRepository.findAll()).hasSize(1);

        // Promotion MEMBER -> MANAGER enqueues one email for Bob
        listener.onAuditEvent(new AuditEvent(
                "MEMBER_ROLE_CHANGED",
                "PROJECT",
                project.getId(),
                alice.getId(),
                Map.of(
                        "memberId", bob.getId().toString(),
                        "role", "MANAGER",
                        "previousRole", "MEMBER"
                )
        ));
        assertThat(outboxEventRepository.findAll())
                .hasSize(2)
                .extracting(e -> e.getPayload().get("to"))
                .containsExactlyInAnyOrder("alice@example.com", "bob@example.com");
    }
}
