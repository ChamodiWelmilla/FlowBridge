package com.flowbridge.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowbridge.api.domain.OutboxMessage;
import com.flowbridge.api.dto.DocumentMessage;
import com.flowbridge.api.repository.OutboxMessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxPublisher {

    private final OutboxMessageRepository outboxMessageRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    @Scheduled(fixedDelayString = "${flowbridge.outbox.poll-interval-ms:1000}")
    public void publishPendingMessages() {
        List<OutboxMessage> messages = outboxMessageRepository.findTop50ByStatusOrderByCreatedAtAsc("PENDING");
        for (OutboxMessage message : messages) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            publish(message);
        }
    }

    private void publish(OutboxMessage outboxMessage) {
        outboxMessage.setAttemptCount(outboxMessage.getAttemptCount() + 1);
        outboxMessage.setLastError(null);
        outboxMessageRepository.save(outboxMessage);

        try {
            DocumentMessage message = objectMapper.readValue(outboxMessage.getPayload(), DocumentMessage.class);
            CorrelationData correlationData = new CorrelationData(outboxMessage.getId());
            rabbitTemplate.convertAndSend(
                    outboxMessage.getExchangeName(),
                    outboxMessage.getRoutingKey(),
                    message,
                    correlationData
            );

            CorrelationData.Confirm confirm = correlationData.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.isAck()) {
                throw new IllegalStateException("RabbitMQ rejected the message: " + confirm.getReason());
            }
            if (correlationData.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ returned the message because it was not routed");
            }

            outboxMessage.setStatus("PUBLISHED");
            outboxMessage.setPublishedAt(Instant.now());
            outboxMessageRepository.save(outboxMessage);
            log.info("Published outbox message [{}] for document [{}]", outboxMessage.getId(), outboxMessage.getDocumentId());
        } catch (IOException | AmqpException | InterruptedException | ExecutionException | TimeoutException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            outboxMessage.setLastError(e.getMessage());
            outboxMessageRepository.save(outboxMessage);
            log.error("Failed to publish outbox message [{}] for document [{}]; it will be retried",
                    outboxMessage.getId(), outboxMessage.getDocumentId(), e);
        } catch (IllegalStateException e) {
            outboxMessage.setLastError(e.getMessage());
            outboxMessageRepository.save(outboxMessage);
            log.error("Failed to publish outbox message [{}] for document [{}]; it will be retried",
                    outboxMessage.getId(), outboxMessage.getDocumentId(), e);
        }
    }
}
