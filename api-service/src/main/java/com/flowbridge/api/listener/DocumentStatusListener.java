package com.flowbridge.api.listener;

import com.flowbridge.api.domain.Document;
import com.flowbridge.api.domain.DocumentEvent;
import com.flowbridge.api.domain.DocumentStatus;
import com.flowbridge.api.dto.DocumentStatusUpdateMessage;
import com.flowbridge.api.repository.DocumentEventRepository;
import com.flowbridge.api.repository.DocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class DocumentStatusListener {

    private final DocumentRepository documentRepository;
    private final DocumentEventRepository documentEventRepository;

    @RabbitListener(queues = "${flowbridge.rabbitmq.status-queue:document.status.queue}")
    @Transactional
    public void onStatusUpdate(DocumentStatusUpdateMessage message) {
        log.info("Received status update event for document [{}]: status=[{}], eventType=[{}]",
                message.getDocumentId(), message.getStatus(), message.getEventType());

        documentRepository.findById(message.getDocumentId()).ifPresentOrElse(doc -> {
            String prevStatus = doc.getStatus() != null ? doc.getStatus().name() : null;
            try {
                DocumentStatus newStatus = DocumentStatus.valueOf(message.getStatus());
                doc.setStatus(newStatus);
                documentRepository.save(doc);

                DocumentEvent event = DocumentEvent.builder()
                        .id("EVT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                        .documentId(doc.getId())
                        .eventType(message.getEventType() != null ? message.getEventType() : "STATUS_UPDATED")
                        .previousStatus(prevStatus)
                        .newStatus(newStatus.name())
                        .payload(message.getPayload())
                        .build();

                documentEventRepository.save(event);
                log.info("Successfully updated document [{}] status to [{}] in api_db", doc.getId(), newStatus);
            } catch (Exception e) {
                log.error("Failed to parse status [{}] for document [{}]: {}", message.getStatus(), doc.getId(), e.getMessage());
            }
        }, () -> log.warn("Document [{}] not found in api_db for status update", message.getDocumentId()));
    }
}
