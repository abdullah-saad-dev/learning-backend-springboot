package com.example.demo.outbox;

import com.example.demo.outbox.port.OutboxEmailMessage;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * Broker-agnostic, idempotent notification email delivery service.
 * <p>
 * Checks {@code processed_outbox_events} before sending via SMTP and records the
 * event UUID immediately afterwards so at-least-once broker redeliveries never
 * send duplicate emails.
 */
@Slf4j
@Service
public class EmailDeliveryService {

    private static final String REQUEST_ID_MDC_KEY = "requestId";

    private final JavaMailSender mailSender;
    private final ProcessedOutboxEventRepository processedOutboxEventRepository;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final OutboxMetrics metrics;
    private final String mailFrom;

    public EmailDeliveryService(
            JavaMailSender mailSender,
            ProcessedOutboxEventRepository processedOutboxEventRepository,
            TransactionTemplate transactionTemplate,
            Clock clock,
            OutboxMetrics metrics,
            @Value("${app.mail.from:no-reply@managable.local}") String mailFrom) {
        this.mailSender = mailSender;
        this.processedOutboxEventRepository = processedOutboxEventRepository;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.metrics = metrics;
        this.mailFrom = mailFrom;
    }

    /**
     * Delivers the email once per {@link OutboxEmailMessage#eventId()}.
     *
     * @return {@code true} if the email was sent, {@code false} if skipped as a duplicate
     */
    public boolean deliverIdempotently(OutboxEmailMessage message) {
        if (message == null || message.eventId() == null) {
            throw new IllegalArgumentException("Outbox email message and eventId are required");
        }
        if (isBlank(message.to()) || isBlank(message.subject()) || isBlank(message.body())) {
            throw new IllegalArgumentException("Invalid outbox email payload: missing to, subject, or body");
        }

        String previousRequestId = MDC.get(REQUEST_ID_MDC_KEY);
        try {
            if (message.requestId() != null && !message.requestId().isBlank()) {
                MDC.put(REQUEST_ID_MDC_KEY, message.requestId());
            }

            if (processedOutboxEventRepository.existsById(message.eventId())) {
                metrics.recordEmailDeduplicated();
                log.atInfo()
                        .setMessage("skipping duplicate outbox email message")
                        .addKeyValue("eventId", message.eventId())
                        .addKeyValue("email", message.to())
                        .log();
                return false;
            }

            SimpleMailMessage mail = new SimpleMailMessage();
            mail.setFrom(mailFrom);
            mail.setTo(message.to());
            mail.setSubject(message.subject());
            mail.setText(message.body());
            mailSender.send(mail);

            transactionTemplate.executeWithoutResult(status ->
                    processedOutboxEventRepository.insertIgnore(message.eventId(), clock.instant()));

            metrics.recordEmailSent();
            log.atInfo()
                    .setMessage("outbox notification email delivered")
                    .addKeyValue("eventId", message.eventId())
                    .addKeyValue("type", message.notificationType())
                    .addKeyValue("email", message.to())
                    .log();
            return true;
        } finally {
            if (previousRequestId != null) {
                MDC.put(REQUEST_ID_MDC_KEY, previousRequestId);
            } else {
                MDC.remove(REQUEST_ID_MDC_KEY);
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
