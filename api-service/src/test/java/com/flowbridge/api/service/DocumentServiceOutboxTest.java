package com.flowbridge.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowbridge.api.domain.Document;
import com.flowbridge.api.domain.DocumentType;
import com.flowbridge.api.domain.OutboxMessage;
import com.flowbridge.api.dto.DocumentMessage;
import com.flowbridge.api.dto.DocumentSubmitRequest;
import com.flowbridge.api.repository.DocumentEventRepository;
import com.flowbridge.api.repository.DocumentRepository;
import com.flowbridge.api.repository.OutboxMessageRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentServiceOutboxTest {

    @Test
    void submitDocumentStoresMessageInOutbox() throws Exception {
        DocumentRepository documentRepository = mock(DocumentRepository.class);
        DocumentEventRepository documentEventRepository = mock(DocumentEventRepository.class);
        OutboxMessageRepository outboxMessageRepository = mock(OutboxMessageRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();

        when(documentRepository.save(any(Document.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        DocumentService documentService = new DocumentService(
                documentRepository,
                documentEventRepository,
                outboxMessageRepository,
                objectMapper
        );
        ReflectionTestUtils.setField(documentService, "exchangeName", "flowbridge.direct");
        ReflectionTestUtils.setField(documentService, "routingKey", "document.received");

        DocumentSubmitRequest request = DocumentSubmitRequest.builder()
                .documentType(DocumentType.INVOICE)
                .senderId("Sender Ltd")
                .receiverId("Receiver Ltd")
                .reference("INV-100")
                .amount(new BigDecimal("125.00"))
                .build();

        documentService.submitDocument(request);

        ArgumentCaptor<OutboxMessage> outboxCaptor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxMessageRepository).save(outboxCaptor.capture());
        OutboxMessage outboxMessage = outboxCaptor.getValue();
        DocumentMessage queuedMessage = objectMapper.readValue(outboxMessage.getPayload(), DocumentMessage.class);

        assertEquals("PENDING", outboxMessage.getStatus());
        assertEquals("flowbridge.direct", outboxMessage.getExchangeName());
        assertEquals("document.received", outboxMessage.getRoutingKey());
        assertEquals("Sender Ltd", queuedMessage.getSenderId());
        assertEquals("Receiver Ltd", queuedMessage.getReceiverId());
        assertNotNull(outboxMessage.getDocumentId());
    }
}
