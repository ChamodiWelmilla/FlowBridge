package com.flowbridge.processing.dto;

import lombok.*;

import java.io.Serializable;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocumentStatusUpdateMessage implements Serializable {

    private String documentId;
    private String status;
    private String eventType;
    private String payload;
}
