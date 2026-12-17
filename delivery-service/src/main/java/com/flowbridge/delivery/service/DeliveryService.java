package com.flowbridge.delivery.service;

import com.flowbridge.delivery.adapter.PartnerAdapter;
import com.flowbridge.delivery.adapter.PartnerAdapterFactory;
import com.flowbridge.delivery.domain.DeliveryAttempt;
import com.flowbridge.delivery.domain.Partner;
import com.flowbridge.delivery.dto.DeliveryResult;
import com.flowbridge.delivery.dto.DocumentDeliverMessage;
import com.flowbridge.delivery.dto.DocumentStatusUpdateMessage;
import com.flowbridge.delivery.repository.DeliveryAttemptRepository;
import com.flowbridge.delivery.repository.PartnerRepository;
import com.flowbridge.delivery.retry.RetryPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class DeliveryService {

    private final DeliveryAttemptRepository deliveryAttemptRepository;
    private final PartnerRepository partnerRepository;
    private final PartnerAdapterFactory adapterFactory;
    private final RetryPolicy retryPolicy;
    private final RabbitTemplate rabbitTemplate;

    @Value("${flowbridge.rabbitmq.exchange:flowbridge.direct}")
    private String directExchangeName;

    @Value("${flowbridge.rabbitmq.status-routing-key:document.status}")
    private String statusRoutingKey;

    @Value("${flowbridge.rabbitmq.dlx-exchange:flowbridge.dlx}")
    private String dlxExchangeName;

    @Transactional
    public void deliverDocument(DocumentDeliverMessage message) {
        String documentId = message.getDocumentId();
        log.info("Processing delivery for document [{}]", documentId);

        String targetCode = message.getTargetPartnerCode();
        Partner partner = partnerRepository.findByPartnerCode(targetCode)
                .orElseGet(() -> partnerRepository.save(Partner.builder()
                        .id("P-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                        .partnerCode(targetCode)
                        .name("Mock Partner " + targetCode)
                        .adapterType("PARTNER_A")
                        .endpointUrl("http://localhost:8083/api/v1/mock-partner/partner-a")
                        .active(true)
                        .build()));

        PartnerAdapter adapter = adapterFactory.getAdapter(partner.getAdapterType());
        int maxRetries = retryPolicy.getMaxRetries();
        boolean delivered = false;

        for (int attemptNum = 1; attemptNum <= maxRetries; attemptNum++) {
            String idempotencyKey = "DELIVERY-" + documentId + "-ATTEMPT-" + attemptNum;

            if (deliveryAttemptRepository.existsByIdempotencyKeyAndStatus(idempotencyKey, "SUCCESS")) {
                log.info("Delivery already succeeded for idempotencyKey [{}], skipping retry", idempotencyKey);
                return;
            }

            log.info("Attempt {}/{} delivering document [{}] via adapter [{}]", 
                    attemptNum, maxRetries, documentId, partner.getAdapterType());

            DeliveryResult result = adapter.deliver(message, idempotencyKey, partner.getEndpointUrl());

            DeliveryAttempt attemptRecord = DeliveryAttempt.builder()
                    .id("ATT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase())
                    .documentId(documentId)
                    .idempotencyKey(idempotencyKey)
                    .partnerId(partner.getId())
                    .attemptNumber(attemptNum)
                    .status(result.isSuccess() ? "SUCCESS" : "FAILED")
                    .responseCode(result.getResponseCode())
                    .errorMessage(result.getErrorMessage())
                    .build();

            deliveryAttemptRepository.save(attemptRecord);

            if (result.isSuccess()) {
                delivered = true;
                publishStatusUpdate(documentId, "DELIVERED", "DELIVERY_SUCCESSFUL", 
                        "Successfully delivered on attempt " + attemptNum + " with code " + result.getResponseCode());
                log.info("Document [{}] DELIVERED successfully on attempt {}", documentId, attemptNum);
                break;
            } else {
                log.warn("Attempt {} failed for document [{}]: {}", attemptNum, documentId, result.getErrorMessage());
                if (attemptNum < maxRetries) {
                    long backoffDelay = retryPolicy.calculateBackoffDelay(attemptNum);
                    publishStatusUpdate(documentId, "RETRY_PENDING", "DELIVERY_RETRY_SCHEDULED", 
                            "Attempt " + attemptNum + " failed. Next retry in " + backoffDelay + "ms");
                    try {
                        Thread.sleep(backoffDelay);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }

        if (!delivered) {
            log.error("All {} delivery attempts exhausted for document [{}]", maxRetries, documentId);
            publishStatusUpdate(documentId, "DELIVERY_FAILED", "DELIVERY_EXHAUSTED", 
                    "Exhausted all " + maxRetries + " delivery attempts");

            rabbitTemplate.convertAndSend(dlxExchangeName, "document.dlq", message);
            log.info("Published failed document [{}] to Dead Letter Queue (DLQ)", documentId);
        }
    }

    private void publishStatusUpdate(String documentId, String newStatus, String eventType, String payload) {
        DocumentStatusUpdateMessage statusMsg = DocumentStatusUpdateMessage.builder()
                .documentId(documentId)
                .status(newStatus)
                .eventType(eventType)
                .payload(payload)
                .build();
        try {
            rabbitTemplate.convertAndSend(directExchangeName, statusRoutingKey, statusMsg);
            log.info("Published status update [{}] for document [{}] via RabbitMQ", newStatus, documentId);
        } catch (Exception e) {
            log.error("Failed to publish status update for document [{}]: {}", documentId, e.getMessage());
        }
    }
}
