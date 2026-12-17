package com.flowbridge.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowbridge.api.domain.OutboxMessage;
import com.flowbridge.api.dto.DocumentMessage;
import com.flowbridge.api.repository.OutboxMessageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxPublisherTest {

    @Test
    void marksMessagePublishedAfterBrokerConfirmation() {
        OutboxMessageRepository repository = mock(OutboxMessageRepository.class);
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        OutboxMessage message = pendingMessage();
        when(repository.findTop50ByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(message));
        doAnswer(invocation -> {
            CorrelationData correlationData = invocation.getArgument(3);
            correlationData.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(DocumentMessage.class), any(CorrelationData.class));

        OutboxPublisher publisher = new OutboxPublisher(repository, rabbitTemplate, new ObjectMapper());
        publisher.publishPendingMessages();

        assertEquals("PUBLISHED", message.getStatus());
        assertNotNull(message.getPublishedAt());
        verify(repository, org.mockito.Mockito.times(2)).save(message);
    }

    @Test
    void leavesMessagePendingWhenBrokerRejectsIt() {
        OutboxMessageRepository repository = mock(OutboxMessageRepository.class);
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
        OutboxMessage message = pendingMessage();
        when(repository.findTop50ByStatusOrderByCreatedAtAsc("PENDING")).thenReturn(List.of(message));
        doAnswer(invocation -> {
            CorrelationData correlationData = invocation.getArgument(3);
            correlationData.getFuture().complete(new CorrelationData.Confirm(false, "broker rejected"));
            return null;
        }).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(DocumentMessage.class), any(CorrelationData.class));

        OutboxPublisher publisher = new OutboxPublisher(repository, rabbitTemplate, new ObjectMapper());
        publisher.publishPendingMessages();

        assertEquals("PENDING", message.getStatus());
        assertEquals("RabbitMQ rejected the message: broker rejected", message.getLastError());
        verify(repository, org.mockito.Mockito.times(2)).save(message);
    }

    private OutboxMessage pendingMessage() {
        return OutboxMessage.builder()
                .id("outbox-1")
                .documentId("DOC-123456")
                .exchangeName("flowbridge.direct")
                .routingKey("document.received")
                .payload("{\"documentId\":\"DOC-123456\"}")
                .status("PENDING")
                .attemptCount(0)
                .build();
    }
}
