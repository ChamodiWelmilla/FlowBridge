# FlowBridge: The Master Architectural Blueprint, Implementation Guide & 100 Interview Questions

---

## 📑 Table of Contents
1. [The Real-World Problem & Enterprise Context](#1-the-real-world-problem--enterprise-context)
2. [Complete System Architecture & Component Topology](#2-complete-system-architecture--component-topology)
3. [Database Architecture & Entity-Relationship (ER) Model](#3-database-architecture--entity-relationship-er-model)
4. [Exhaustive Code Implementation Walkthrough (Every Inch of the Pipeline)](#4-exhaustive-code-implementation-walkthrough-every-inch-of-the-pipeline)
   - [4.1 Ingestion & Edge Security (`api-service`)](#41-ingestion--edge-security-api-service)
   - [4.2 RabbitMQ Message Broker Topology & Serialization](#42-rabbitmq-message-broker-topology--serialization)
   - [4.3 Asynchronous State Machine & Business Rules Validation (`processing-service`)](#43-asynchronous-state-machine--business-rules-validation-processing-service)
   - [4.4 Synchronous gRPC & Protocol Buffers Subsystem (Port 9090)](#44-synchronous-grpc--protocol-buffers-subsystem-port-9090)
   - [4.5 Outbound Delivery, Exponential Backoff Retries & Idempotency (`delivery-service`)](#45-outbound-delivery-exponential-backoff-retries--idempotency-delivery-service)
   - [4.6 Fault Tolerance, Dead-Letter Queue (DLQ) & Self-Healing Reprocessing](#46-fault-tolerance-dead-letter-queue-dlq--self-healing-reprocessing)
   - [4.7 Post-Delivery Collaboration, Digital Signatures & Lifecycle Actions](#47-post-delivery-collaboration-digital-signatures--lifecycle-actions)
   - [4.8 Frontend Architecture & Multi-Tab State Synchronization (`frontend`)](#48-frontend-architecture--multi-tab-state-synchronization-frontend)
   - [4.9 Observability, Actuator Metrics & Prometheus Scraping](#49-observability-actuator-metrics--prometheus-scraping)
5. [100 Technical Interview Questions & Direct Answers](#5-100-technical-interview-questions--direct-answers)
   - [Category 1: High-Level Architecture & Microservices Design (Q1–Q10)](#category-1-high-level-architecture--microservices-design-q1q10)
   - [Category 2: Asynchronous Messaging & RabbitMQ Deep Dive (Q11–Q20)](#category-2-asynchronous-messaging--rabbitmq-deep-dive-q11q20)
   - [Category 3: gRPC, Protocol Buffers & Inter-Service RPC (Q21–Q30)](#category-3-grpc-protocol-buffers--inter-service-rpc-q21q30)
   - [Category 4: Database Design, Schema & PostgreSQL Modeling (Q31–Q40)](#category-4-database-design-schema--postgresql-modeling-q31q40)
   - [Category 5: Business Logic, 3-Way PO Matching & Fraud Protection (Q41–Q50)](#category-5-business-logic-3-way-po-matching--fraud-protection-q41q50)
   - [Category 6: State Machine Engine & Audit Event Logging (Q51–Q60)](#category-6-state-machine-engine--audit-event-logging-q51q60)
   - [Category 7: Fault Tolerance, Idempotency & Dead-Letter Queue (DLQ) (Q61–Q70)](#category-7-fault-tolerance-idempotency--dead-letter-queue-dlq-q61q70)
   - [Category 8: Enterprise Security, JWT & Multi-Tenancy (Q71–Q80)](#category-8-enterprise-security-jwt--multi-tenancy-q71q80)
   - [Category 9: Observability, Metrics & Performance (Micrometer/Prometheus) (Q81–Q90)](#category-9-observability-metrics--performance-micrometerprometheus-q81q90)
   - [Category 10: Containerization, DevOps, Testing & Production Edge Cases (Q91–Q100)](#category-10-containerization-devops-testing--production-edge-cases-q91q100)

---

## 1. The Real-World Problem & Enterprise Context

### 1.1 The Business Domain
In enterprise business-to-business (B2B) trade networks (analogous to Pagero, Basware, SAP Ariba, or Tungsten Network), enterprises exchange high volumes of financial transactions:
- **Purchase Orders (ORDER)**: Commercial commitments issued by buyers specifying products, quantities, delivery terms, and agreed prices.
- **Invoices (INVOICE)**: Formal payment claims issued by sellers upon order fulfillment.
- **Credit Notes (CREDIT_NOTE)**: Financial adjustment documents reducing an invoice balance due to damaged goods, return of merchandise, or billing discrepancies.

### 1.2 Fatal Flaws of Traditional Implementations
1. **Synchronous Blocking REST Cascades**:
   When an enterprise submits a 500-line invoice over standard REST, traditional backends execute schema validation, database queries, inventory reservations, and outbound partner HTTP requests in the same request thread. If the partner gateway is slow or down, the calling thread hangs. Under moderate load, the Tomcat thread pool exhausts (thread starvation), causing cascading timeouts across the entire platform.
2. **Duplicate Billing & Over-Credit Fraud**:
   Without centralized relational cross-referencing, dishonest or buggy supplier systems can bill against canceled or closed purchase orders, submit identical invoices multiple times, or issue credit notes exceeding the total value of the original invoice.
3. **Data Loss During Downstream Outages**:
   If an external enterprise system experiences downtime, standard synchronous systems drop incoming payloads with HTTP 500 Internal Server Error, leaving transactions in an unknown, unrecoverable state.

### 1.3 What FlowBridge Solves
FlowBridge provides a production-grade, distributed solution:
- **Non-blocking Ingestion**: Submissions complete in `< 20ms`, returning an HTTP `202 Accepted` response with an immutable tracking ID (`DOC-XXXXXX`), delegating heavy work to RabbitMQ.
- **Database-Driven Financial Integrity**: PostgreSQL automatically cross-checks invoice amounts against purchase orders (3-Way PO Matching) and enforces strict credit caps.
- **Resilient 6-Stage State Machine**: Strictly tracks every document through deterministic states with immutable audit events.
- **Guaranteed At-Least-Once Delivery with Deduplication**: Retries partner calls using bounded exponential backoff and prevents double-billing using database-enforced idempotency hashes.
- **Dead-Letter Queue (DLQ) Error Quarantine**: Corrupted or failing messages are safely isolated without blocking healthy traffic, complete with self-healing reprocessing endpoints.
- **Dual-Protocol Communication**: Asynchronous AMQP for high-throughput pipeline execution, paired with synchronous gRPC/Protobuf over HTTP/2 for sub-millisecond inter-service queries.

---

## 2. Complete System Architecture & Component Topology

```mermaid
flowchart TD
    Client["Client Trading Partner / ERP"]
    UI["React & TypeScript Dashboard (Port 3000)"]

    subgraph Edge ["api-service (Port 8081)"]
        JWT["JWT Auth & Security Filter"]
        DOC_CTRL["DocumentController"]
        DOC_SRV["DocumentService"]
        GRPC_CLIENT["DocumentGrpcClientService"]
    end

    subgraph Messaging ["RabbitMQ Message Broker (Ports 5672, 15672)"]
        EX_DIRECT["flowbridge.direct (Direct Exchange)"]
        Q_RECV["document.received.queue"]
        Q_DELIV["document.deliver.queue"]
        EX_DLX["flowbridge.dlx (Dead Letter Exchange)"]
        Q_DLQ["document.dlq (Dead Letter Queue)"]
    end

    subgraph Processing ["processing-service (Port 8082, gRPC 9090)"]
        CONSUMER_PROC["DocumentConsumer"]
        STATE_ENG["ProcessingService (State Machine)"]
        FACTORY["DocumentProcessorFactory"]
        INV_PROC["InvoiceProcessor (3-Way PO Match)"]
        ORD_PROC["OrderProcessor"]
        CRD_PROC["CreditNoteProcessor (Over-Credit Guard)"]
        GRPC_SRV["DocumentValidationGrpcServiceImpl (Port 9090)"]
        DLQ_CTRL["DeadLetterQueueController"]
    end

    subgraph Delivery ["delivery-service (Port 8083)"]
        CONSUMER_DELIV["DeliveryConsumer"]
        DELIV_SRV["DeliveryService"]
        ADAPTER_FAC["PartnerAdapterFactory"]
        ADAPTERS["Partner Adapters (A, B, C)"]
        RETRY["RetryPolicy (Backoff 1s, 2s, 4s)"]
    end

    subgraph Persistence ["PostgreSQL Database (Port 5432)"]
        T_USERS[("users")]
        T_DOCS[("documents")]
        T_ITEMS[("document_items")]
        T_EVENTS[("document_events")]
        T_PARTNERS[("partners")]
        T_ATTEMPTS[("delivery_attempts")]
    end

    subgraph External ["External Simulated Partners"]
        EXT_PARTNER["Mock Partner Endpoints"]
    end

    Client -->|REST / JSON| JWT
    UI -->|REST / JWT| JWT
    JWT --> DOC_CTRL
    DOC_CTRL --> DOC_SRV
    DOC_SRV -->|Transactional Write| T_DOCS
    DOC_SRV -->|Transactional Write| T_ITEMS
    DOC_SRV -->|Transactional Write| T_EVENTS
    DOC_SRV -->|AMQP: document.received| EX_DIRECT
    DOC_CTRL -.->|Sync gRPC Port 9090| GRPC_CLIENT
    GRPC_CLIENT -.->|HTTP/2 Protobuf| GRPC_SRV

    EX_DIRECT -->|document.received| Q_RECV
    Q_RECV --> CONSUMER_PROC
    CONSUMER_PROC --> STATE_ENG
    STATE_ENG --> FACTORY
    FACTORY --> INV_PROC & ORD_PROC & CRD_PROC
    INV_PROC & ORD_PROC & CRD_PROC -->|Query PO & Invoice| T_DOCS
    STATE_ENG -->|Update Status & Events| T_DOCS & T_EVENTS
    STATE_ENG -->|AMQP: document.deliver| EX_DIRECT
    STATE_ENG -.->|Failures| EX_DLX

    EX_DIRECT -->|document.deliver| Q_DELIV
    Q_DELIV --> CONSUMER_DELIV
    CONSUMER_DELIV --> DELIV_SRV
    DELIV_SRV --> ADAPTER_FAC
    ADAPTER_FAC --> ADAPTERS
    ADAPTERS -->|Outbound HTTP| EXT_PARTNER
    DELIV_SRV -->|Record Attempt & Idempotency| T_ATTEMPTS
    DELIV_SRV -->|Update Status & Events| T_DOCS & T_EVENTS
    DELIV_SRV -.->|Retry Exhausted| EX_DLX

    EX_DLX -->|document.dlq| Q_DLQ
    Q_DLQ -.-> DLQ_CTRL
    DLQ_CTRL -->|Reprocess API| EX_DIRECT
```

---

## 3. Database Architecture & Entity-Relationship (ER) Model

### 3.1 Entity-Relationship (ER) Diagram

```mermaid
erDiagram
    USERS ||--o{ DOCUMENTS : "initiates (sender_id)"
    USERS ||--o{ DOCUMENTS : "receives (receiver_id)"
    DOCUMENTS ||--|{ DOCUMENT_ITEMS : "contains"
    DOCUMENTS ||--o{ DOCUMENT_EVENTS : "records"
    DOCUMENTS ||--o{ DELIVERY_ATTEMPTS : "dispatches"
    PARTNERS ||--o{ DELIVERY_ATTEMPTS : "targeted by"

    USERS {
        VARCHAR_64 id PK "User UUID"
        VARCHAR_100 email UK "Login corporate email"
        VARCHAR_150 enterprise_name UK "Enterprise legal entity name"
        VARCHAR_255 password "BCrypt hashed credential"
        VARCHAR_50 role "ROLE_USER, ROLE_ADMIN"
        TIMESTAMPTZ created_at
    }

    DOCUMENTS {
        VARCHAR_64 id PK "DOC-XXXXXX tracking ID"
        VARCHAR_100 external_reference "Client invoice/order reference"
        VARCHAR_50 document_type "INVOICE, ORDER, CREDIT_NOTE"
        VARCHAR_100 sender_id FK "References users.enterprise_name"
        VARCHAR_100 receiver_id FK "References users.enterprise_name"
        NUMERIC_15_2 amount "Total monetary value"
        VARCHAR_50 status "RECEIVED, VALIDATING, DELIVERED, etc."
        VARCHAR_100 po_reference "Order cross-reference for 3-way match"
        VARCHAR_100 original_invoice_reference "Invoice reference for Credit Notes"
        VARCHAR_200 signature_data "Cryptographic digital seal"
        VARCHAR_100 signed_by "Signer authorized name"
        VARCHAR_100 signer_role "Signer job title"
        VARCHAR_1000 action_comments "Approval/rejection notes"
        TIMESTAMPTZ action_timestamp
        BIGINT version "Optimistic locking version field"
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    DOCUMENT_ITEMS {
        VARCHAR_64 id PK "ITM-XXXXXX line item ID"
        VARCHAR_64 document_id FK "References documents.id (CASCADE)"
        VARCHAR_100 item_sku "Stock keeping unit"
        VARCHAR_200 item_name "Product or service name"
        VARCHAR_500 description "Item details"
        NUMERIC_12_2 quantity "Billed or ordered count"
        NUMERIC_12_2 unit_price "Price per unit"
        NUMERIC_5_2 tax_rate "Tax percentage"
        NUMERIC_15_2 line_total "quantity * unit_price + tax"
    }

    DOCUMENT_EVENTS {
        VARCHAR_64 id PK "EVT-XXXXXX sequential audit ID"
        VARCHAR_64 document_id FK "References documents.id"
        VARCHAR_50 event_type "DOCUMENT_RECEIVED, VALIDATION_PASSED, etc."
        VARCHAR_50 previous_status "State before transition"
        VARCHAR_50 new_status "State after transition"
        TEXT payload "Diagnostic metadata or failure reason"
        TIMESTAMPTZ created_at "Immutable transition timestamp"
    }

    PARTNERS {
        VARCHAR_64 id PK "PRT-XXXXXX identifier"
        VARCHAR_100 partner_code UK "Unique routing code (PARTNER_A)"
        VARCHAR_255 name "External partner company name"
        VARCHAR_50 adapter_type "REST, SOAP, AS2"
        VARCHAR_255 endpoint_url "Target API delivery webhook"
        BOOLEAN active "Operational status flag"
    }

    DELIVERY_ATTEMPTS {
        VARCHAR_64 id PK "ATT-XXXXXX identifier"
        VARCHAR_64 document_id "Target document ID"
        VARCHAR_128 idempotency_key UK "SHA-256 hash preventing duplicate sends"
        VARCHAR_64 partner_id FK "References partners.id"
        INT attempt_number "Retry count (1, 2, 3)"
        VARCHAR_50 status "SUCCESS, FAILED, RETRY_PENDING"
        INT response_code "HTTP response status code"
        TEXT error_message "Diagnostic failure payload"
        TIMESTAMPTZ attempted_at "Dispatch timestamp"
    }
```

---

## 4. Exhaustive Code Implementation Walkthrough (Every Inch of the Pipeline)

### 4.1 Ingestion & Edge Security (`api-service`)

#### Location: `api-service/src/main/java/com/flowbridge/api/`
- **`SecurityConfig.java`**: Configures Spring Security with stateless session management (`SessionCreationPolicy.STATELESS`). Exposes `/api/v1/auth/**`, `/swagger-ui/**`, and `/actuator/**` publicly while locking down `/api/v1/documents/**`.
- **`JwtTokenProvider.java`**: Generates and validates HMAC-SHA256 tokens using a 256-bit secret key. Embeds the user’s `enterprise_name` and roles into the JWT claims.
- **`JwtAuthenticationFilter.java`**: Intercepts every incoming request, parses the `Authorization: Bearer <token>` header, validates the signature, and sets an authenticated `UsernamePasswordAuthenticationToken` into Spring's `SecurityContextHolder`.
- **`DocumentController.java` (`POST /api/v1/documents`)**:
  - Automatically sets `senderId = userDetails.getUsername()` if omitted.
  - Calls `DocumentService.submitDocument(request)`.
  - Immediately returns an HTTP `202 Accepted` response with status `PROCESSING`.
- **`DocumentService.java`**:
  - Generates a collision-resistant document identifier: `DOC-` + 6 random alphanumeric characters.
  - Constructs `Document`, maps line items to `DocumentItem`, and persists to PostgreSQL.
  - Inserts the initial audit record into `document_events` (`eventType = "DOCUMENT_RECEIVED"`).
  - Publishes `DocumentMessage` to RabbitMQ exchange `flowbridge.direct` with routing key `document.received`.
  - Enforces multi-tenancy in `validateEnterpriseAccess(doc, enterpriseName)`: throws HTTP `403 Forbidden` if the calling user is neither the document's sender nor receiver.

---

### 4.2 RabbitMQ Message Broker Topology & Serialization

#### Location: `processing-service/src/main/java/com/flowbridge/processing/config/RabbitMQProcessingConfig.java`
- **Exchange Declaration**:
  - Direct exchange `flowbridge.direct` (durable, non-auto-delete) for standard processing pipelines.
  - Dead-letter exchange `flowbridge.dlx` for quarantined messages.
- **Queue Declaration with DLX Bindings**:
  ```java
  @Bean
  public Queue documentReceivedQueue() {
      return QueueBuilder.durable("document.received.queue")
              .withArgument("x-dead-letter-exchange", "flowbridge.dlx")
              .withArgument("x-dead-letter-routing-key", "document.dlq")
              .build();
  }

  @Bean
  public Queue documentDeliverQueue() {
      return QueueBuilder.durable("document.deliver.queue")
              .withArgument("x-dead-letter-exchange", "flowbridge.dlx")
              .withArgument("x-dead-letter-routing-key", "document.dlq")
              .build();
  }

  @Bean
  public Queue deadLetterQueue() {
      return QueueBuilder.durable("document.dlq").build();
  }
  ```
- **Serialization**: Both producer and consumer register `Jackson2JsonMessageConverter`, converting payloads to UTF-8 JSON bytes with `__TypeId__` metadata for seamless POJO mapping.

---

### 4.3 Asynchronous State Machine & Business Rules Validation (`processing-service`)

#### Location: `processing-service/src/main/java/com/flowbridge/processing/`
- **`DocumentConsumer.java`**: Consumes `DocumentMessage` from `document.received.queue` and delegates to `ProcessingService.processIncomingDocument()`.
- **`ProcessingService.java`**:
  - **State Transition 1 (RECEIVED ➔ VALIDATING)**: Persists `VALIDATING` status and writes a `VALIDATION_STARTED` event record.
  - **Strategy Resolution**: Calls `DocumentProcessorFactory.getProcessor(docType)`.
  - **Execution of Validation Rules**:
    - **`InvoiceProcessor.java` (3-Way PO Matching)**:
      - Validates `amount > 0`.
      - Extracts `poReference` and queries `documentRepository.findFirstByExternalReferenceAndDocumentTypeOrderByCreatedAtDesc(poRef, ORDER)`.
      - Fails with `"Purchase Order reference '...' was not found"` if no matching PO exists.
      - Fails with `"Referenced Purchase Order is Declined or Closed"` if the PO is in `DECLINED`, `REVISION_REJECTED`, or `VALIDATION_FAILED` status.
    - **`CreditNoteProcessor.java` (Over-Credit Protection)**:
      - Extracts `originalInvoiceReference` and queries for the parent `INVOICE`.
      - Fails with `"Original Invoice reference was not found"` if absent.
      - Compares monetary amounts: throws `"Credit Note amount ($X) exceeds total of original invoice ($Y)"` if the refund amount exceeds the original billed total.
    - **`OrderProcessor.java`**:
      - Validates amount and logs telemetry if standard `ORD-` or `PO-` prefixes are missing.
  - **State Transition 2 (VALIDATING ➔ VALIDATED)**: On validation success, writes `VALIDATION_PASSED` event record.
  - **State Transition 3 (VALIDATED ➔ PROCESSING)**: Executes domain enrichment and calculations, writing `PROCESSING_STARTED` event record.
  - **State Transition 4 (PROCESSING ➔ DELIVERING)**: Prepares `DocumentDeliverMessage`, publishes to `flowbridge.direct` with routing key `document.deliver`, and writes `DELIVERY_INITIATED` event record.
  - **Error Handling**: On any validation exception, calls `transitionToFailed()`, writing `VALIDATION_FAILED` status and sanitizing technical stack traces into readable audit failure payloads.

---

### 4.4 Synchronous gRPC & Protocol Buffers Subsystem (Port 9090)

#### Location: `processing-service` & `api-service`
- **Proto Schema Contract (`src/main/proto/document_service.proto`)**:
  - Defines `DocumentGrpcRequest`, `DocumentGrpcResponse`, and `DocumentValidationGrpcService` service stubs.
- **Server Implementation (`processing-service/src/main/java/com/flowbridge/processing/grpc/DocumentValidationGrpcServiceImpl.java`)**:
  - Annotated with `@GrpcService`, running an embedded Netty server on port `9090`.
  - Implements `validateDocument(request, responseObserver)`: constructs an in-memory `DocumentMessage`, converts Protobuf `double` to `BigDecimal.valueOf(request.getAmount())`, runs `processor.validate(message)`, and returns a strongly-typed `DocumentGrpcResponse` (`isValid = true`, `status = "VALIDATED"`).
  - Implements `getDocumentStatus(request, responseObserver)`: queries PostgreSQL directly for instant document status lookups.
- **Client Implementation (`api-service/src/main/java/com/flowbridge/api/service/DocumentGrpcClientService.java`)**:
  - Injects `@GrpcClient("processing-service")` to manage a thread-safe `DocumentValidationGrpcServiceBlockingStub`.
  - Configured in `application.yml` with `static://localhost:9090` and `PLAINTEXT` negotiation.
  - Exposes `GET /api/v1/documents/{id}/grpc-status` in `DocumentController.java` to trigger direct inter-service RPC verification.

---

### 4.5 Outbound Delivery, Exponential Backoff Retries & Idempotency (`delivery-service`)

#### Location: `delivery-service/src/main/java/com/flowbridge/delivery/`
- **`DeliveryConsumer.java`**: Consumes from `document.deliver.queue` and delegates to `DeliveryService.deliverDocument()`.
- **`DeliveryService.java`**:
  - **Idempotency Protection**: Generates an idempotency key: `IDEMP-<documentId>-<partnerId>-<attemptNumber>`.
  - Writes a record into `delivery_attempts` table. The unique constraint `uk_idempotency_key` guarantees that if a message is redelivered over AMQP, duplicate remote side-effects are blocked.
  - **Adapter Pattern (`PartnerAdapterFactory`)**: Resolves partner implementation based on `adapter_type`:
    - `PartnerAAdapter` (Simulated REST HTTP dispatch)
    - `PartnerBAdapter` (Simulated AS2 dispatch)
    - `PartnerCAdapter` (Simulated SOAP XML dispatch)
  - **Retry Policy (`RetryPolicy.java`)**:
    - Executes up to 3 delivery attempts with exponential backoff:
      - Attempt 1: immediate execution
      - Attempt 2: 1000ms delay
      - Attempt 3: 2000ms delay
  - **Success Path**:
    - Updates `documents.status = DELIVERED`.
    - Writes `DOCUMENT_DELIVERED` event record.
    - Records `SUCCESS` in `delivery_attempts`.
  - **Failure Path**:
    - If all 3 attempts fail, updates `documents.status = DELIVERY_FAILED`.
    - Records `DELIVERY_FAILED` event record.
    - Message is rejected (`requeue = false`), routing it to `flowbridge.dlx` ➔ `document.dlq`.

---

### 4.6 Fault Tolerance, Dead-Letter Queue (DLQ) & Self-Healing Reprocessing

#### Location: `processing-service/src/main/java/com/flowbridge/processing/controller/DeadLetterQueueController.java`
- **Quarantine Isolation**: Any document that fails validation or partner delivery is quarantined in `document.dlq` without blocking worker threads.
- **Inspection API (`GET /api/v1/dead-letter/documents`)**:
  - Returns a list of all documents with status `VALIDATION_FAILED` or `DELIVERY_FAILED`.
  - Exposes the failure reason from `document_events.payload` for operator inspection.
- **Reprocessing API (`POST /api/v1/dead-letter/reprocess/{documentId}`)**:
  - Retrieves the failed document entity from PostgreSQL.
  - Reconstructs a clean `DocumentMessage` DTO.
  - Re-injects the message directly into the pipeline (`processIncomingDocument()`), allowing self-healing recovery once underlying partner or master data issues are resolved.

---

### 4.7 Post-Delivery Collaboration, Digital Signatures & Lifecycle Actions

#### Location: `api-service/src/main/java/com/flowbridge/api/service/DocumentService.java` (`processDocumentAction`)
Once a document reaches `DELIVERED`, the recipient enterprise can collaborate on the document via `POST /api/v1/documents/{id}/action`:
1. **`ACCEPT` / `SIGN`**:
   - Updates status to **`ACCEPTED`**.
   - Generates digital signature metadata:
     - `signed_by`: Name of the authorized representative.
     - `signer_role`: Title (e.g., "Director of Finance").
     - `signature_data`: Cryptographic token `SIG-<UUID>-<ENTERPRISE_NAME>`.
   - Records `DOCUMENT_ACCEPTED_AND_SIGNED` event.
2. **`DECLINE`**:
   - Updates status to **`DECLINED`**.
   - Permanently closes the document; any subsequent action attempts throw an exception.
3. **`REQUEST_CHANGE`**:
   - Updates status to **`CHANGE_REQUESTED`**.
   - Records `requested_by` as the current enterprise.
   - Guard rule: The party who requested the revision cannot accept their own proposal; only the counter-party can respond (`REVISION_ACCEPTED` or counter-revision).
4. **`OPEN`**:
   - Updates status to **`OPENED`** when the recipient views the document details.

---

### 4.8 Frontend Architecture & Multi-Tab State Synchronization (`frontend`)

#### Location: `frontend/src/`
- **Tech Stack**: React 18, TypeScript, Tailwind CSS, Lucide React icons, Vite dev server.
- **State Tracker (`DocumentListTracker.tsx`)**:
  - Color-coded badges: `ACCEPTED` (Green), `DELIVERED` (Sage), `DECLINED` / `FAILED` (Red).
  - Consistent typography (`text-xs font-semibold`).
  - Row click navigates to a dedicated new tab (`?docId=...`).
- **Lifecycle Tracker (`LifecycleTracker.tsx`)**:
  - Renders a step-by-step visual progression of the 6-stage state machine.
  - Displays sequential audit history from `document_events`.
  - Contextual action buttons based on user role and current document state (`Sign & Approve`, `Decline`, `Request Changes`).
- **Multi-Tab Synchronization**:
  - Uses native browser storage/broadcast events to propagate state updates across multiple open browser tabs instantly without continuous server polling.

---

### 4.9 Observability, Actuator Metrics & Prometheus Scraping

#### Location: Microservice `application.yml` & Actuator Endpoints
- **Endpoints**:
  - `/actuator/health`: Liveness and readiness status (checks PostgreSQL, RabbitMQ broker, and disk space).
  - `/actuator/metrics`: Internal JVM, memory, and thread metrics.
  - `/actuator/prometheus`: OpenMetrics-formatted telemetry.
- **Latency Percentile Distribution**:
  ```yaml
  management:
    endpoints:
      web:
        exposure:
          include: health,info,metrics,prometheus
    metrics:
      distribution:
        percentiles:
          http.server.requests: 0.50, 0.95, 0.99
        percentiles-histogram:
          http.server.requests: true
  ```
- **Tracked Percentiles**:
  - **p50 (Median)**: General user experience (~15-25ms).
  - **p95**: Tail latency during peak loads.
  - **p99**: Worst-case latency spikes (e.g., database connection pool wait times or garbage collection).

---

## 5. 100 Technical Interview Questions & Direct Answers

### Category 1: High-Level Architecture & Microservices Design (Q1–Q10)

#### Q1: What is the core business problem FlowBridge solves?
**Answer:** It eliminates blocking HTTP timeouts, duplicate billing, and manual reconciliation in B2B transactions by providing asynchronous document ingestion, automated 3-way PO matching, and guaranteed delivery across trading networks.

#### Q2: Why did you architect FlowBridge into 3 decoupled microservices instead of a monolith?
**Answer:** To decouple high-volume REST ingestion (`api-service`) from CPU-heavy business validation (`processing-service`) and I/O-heavy external partner network calls (`delivery-service`), allowing independent autoscaling and fault isolation.

#### Q3: What is the exact data path when a document is submitted?
**Answer:** Client REST call ➔ `api-service` validates payload, persists `RECEIVED` status in DB, returns `202 Accepted` ➔ Publishes to RabbitMQ `document.received.queue` ➔ `processing-service` consumes, executes state machine and validations ➔ Publishes to `document.deliver.queue` ➔ `delivery-service` consumes and dispatches to external partner adapter.

#### Q4: Why return HTTP `202 Accepted` instead of `200 OK` or `201 Created`?
**Answer:** `202 Accepted` is the HTTP specification standard for asynchronous processing; it signals that the request has been accepted for validation and queueing, but processing is not yet completed.

#### Q5: How do services communicate with each other?
**Answer:** Asynchronously via RabbitMQ AMQP queues for event-driven document processing pipelines, and synchronously via gRPC/Protobuf on port 9090 for low-latency internal validation and status checks.

#### Q6: How does the system prevent cascading failures when an external partner is down?
**Answer:** `delivery-service` isolates partner dispatches using an asynchronous queue, applying bounded exponential backoff retries. If the partner stays down, the message is quarantined in a Dead-Letter Queue (DLQ), preventing queue blockage.

#### Q7: What are the trade-offs of using a shared PostgreSQL database across services?
**Answer:** Trade-off: Simplifies immediate consistency, transactional audit logging, and relational joins; drawback: tighter database schema coupling between microservices compared to a strict Database-per-Service pattern.

#### Q8: How would you transition FlowBridge to a strict Database-per-Service architecture?
**Answer:** Split schemas into `api_db`, `processing_db`, and `delivery_db`, replace cross-table relational joins with RabbitMQ domain events (e.g., `DocumentValidatedEvent`), and use the Saga pattern for distributed transactions.

#### Q9: What is the role of the API Gateway in your architecture?
**Answer:** `api-service` acts as the edge entrypoint: it authenticates users via JWT, enforces Role-Based Access Control, validates JSON schema payloads, and generates unique document tracking IDs.

#### Q10: How does FlowBridge ensure zero message loss across services?
**Answer:** Combining durable RabbitMQ queues, persistent messages (`deliveryMode = 2`), manual AMQP acknowledgments, database transaction boundaries before message publishing, and DLQ quarantine.

---

### Category 2: Asynchronous Messaging & RabbitMQ Deep Dive (Q11–Q20)

#### Q11: Which RabbitMQ exchange types does FlowBridge use and why?
**Answer:** `DirectExchange` (`flowbridge.direct` and `flowbridge.dlx`). Direct exchanges route messages strictly based on exact matching routing keys (`document.received`, `document.deliver`, `document.dlq`), providing predictable, fast routing.

#### Q12: What specific queues are declared in RabbitMQ?
**Answer:** 
1. `document.received.queue` (listened to by `processing-service`)
2. `document.deliver.queue` (listened to by `delivery-service`)
3. `document.dlq` (quarantine queue for unprocessable/failed messages)

#### Q13: What happens if RabbitMQ crashes while a message is in a queue?
**Answer:** Queues are declared durable (`durable = true`) and messages are published with persistent delivery mode, so RabbitMQ recovers messages from disk upon restart.

#### Q14: How does Spring AMQP handle message serialization?
**Answer:** Using `Jackson2JsonMessageConverter`, which serializes Java DTOs to UTF-8 JSON payloads with `__TypeId__` metadata headers for automated deserialization.

#### Q15: What is message acknowledgment (ACK) and how is it configured?
**Answer:** AMQP acknowledgment informs the broker that a consumer processed a message. On success, an `ACK` removes it from the queue; on unexpected unhandled exceptions, a `NACK` triggers retry or DLX routing.

#### Q16: How do you prevent a poison message from looping infinitely?
**Answer:** Configure queue dead-letter routing (`x-dead-letter-exchange` and `x-dead-letter-routing-key`). After maximum retry attempts, the rejected message is sent to `document.dlq` without requeueing.

#### Q17: What is the difference between RabbitMQ and Apache Kafka for this use case?
**Answer:** RabbitMQ is an AMQP broker optimized for complex transactional routing, individual message acknowledgments, and dead-lettering; Kafka is a distributed append-only commit log optimized for high-volume stream replay and event sourcing.

#### Q18: What is prefetch count in RabbitMQ and why does it matter?
**Answer:** Prefetch limits the number of unacknowledged messages assigned to a worker concurrent consumer; setting it prevents a single worker from buffering all messages while other workers sit idle.

#### Q19: How are Dead Letter Exchanges (DLX) configured on your queues?
**Answer:** When declaring `document.received.queue` and `document.deliver.queue`, we set arguments: `.withArgument("x-dead-letter-exchange", "flowbridge.dlx")` and `.withArgument("x-dead-letter-routing-key", "document.dlq")`.

#### Q20: Can you reprocess messages from the DLQ automatically?
**Answer:** Yes, via the administrative endpoint `POST /api/v1/dead-letter/reprocess/{documentId}`, which fetches the document from the database and re-publishes it to `document.received.queue`.

---

### Category 3: gRPC, Protocol Buffers & Inter-Service RPC (Q21–Q30)

#### Q21: Why add gRPC when RabbitMQ is already in place?
**Answer:** RabbitMQ is asynchronous (fire-and-forget). gRPC provides synchronous, sub-millisecond point-to-point RPCs when a service immediately needs a validation response or status check without waiting on queue latency.

#### Q22: What are Protocol Buffers and how do they differ from JSON?
**Answer:** Protobuf is a binary serialization format with a strongly-typed `.proto` contract. It is 3-10x smaller, faster to serialize/deserialize, and uses field index tags instead of verbose string keys.

#### Q23: What RPC methods are defined in `document_service.proto`?
**Answer:**
1. `rpc ValidateDocument (DocumentGrpcRequest) returns (DocumentGrpcResponse);`
2. `rpc GetDocumentStatus (DocumentGrpcRequest) returns (DocumentGrpcResponse);`

#### Q24: What transport protocol does gRPC use under the hood?
**Answer:** HTTP/2, which supports binary framing, header compression (HPACK), multiplexed streams over a single TCP connection, and bidirectional streaming.

#### Q25: How is the gRPC server implemented in `processing-service`?
**Answer:** Annotated with `@GrpcService` extending the generated `DocumentValidationGrpcServiceGrpc.DocumentValidationGrpcServiceImplBase`, listening on port 9090.

#### Q26: How does `api-service` call the gRPC server?
**Answer:** Using `@GrpcClient("processing-service")` to inject a `DocumentValidationGrpcServiceBlockingStub` with a static channel target `static://localhost:9090`.

#### Q27: Why did we need `javax.annotation-api` in Java 17 for gRPC?
**Answer:** The `protoc-gen-grpc-java` compiler generates code referencing `@javax.annotation.Generated`, which was removed from the standard JDK in Java 9+; adding the dependency restores compilation.

#### Q28: How do you handle exceptions in gRPC?
**Answer:** By capturing application exceptions and returning appropriate gRPC `Status` codes (e.g., `Status.NOT_FOUND`, `Status.INVALID_ARGUMENT`) via `StreamObserver.onError(status.asRuntimeException())` or embedded status flags.

#### Q29: What is the difference between blocking and non-blocking gRPC stubs?
**Answer:** `BlockingStub` blocks the calling thread until a response returns (synchronous); `FutureStub` returns a `ListenableFuture`; `Stub` uses asynchronous `StreamObserver` callbacks.

#### Q30: Why disable gRPC server autoconfiguration in `api-service` and `delivery-service`?
**Answer:** Both services only act as gRPC clients. If the gRPC server autoconfiguration remained active, both would attempt to bind to port 9090 on the same host, throwing `java.net.BindException: Address already in use`.

---

### Category 4: Database Design, Schema & PostgreSQL Modeling (Q31–Q40)

#### Q31: Why did you choose PostgreSQL over a NoSQL database like MongoDB?
**Answer:** B2B financial documents require ACID transactions, strict relational foreign keys (documents to items, events, users), and arbitrary-precision decimal mathematics for financial accounting compliance.

#### Q32: What is the purpose of the `version` column in the `documents` table?
**Answer:** Implements JPA `@Version` optimistic locking. If two transactions read version 1 and both attempt to write, the second update fails with `OptimisticLockException` because the version incremented to 2.

#### Q33: Why did you model `sender_id` and `receiver_id` as strings instead of foreign key integers?
**Answer:** They map directly to unique enterprise names (`enterprise_name`), allowing business-level multi-tenancy and readability across external APIs while remaining indexed.

#### Q34: What indexes would you add to the `documents` table to optimize read queries?
**Answer:**
1. Composite index on `(sender_id, created_at DESC)` and `(receiver_id, created_at DESC)` for tenant document listings.
2. Index on `(external_reference, document_type)` for 3-way matching queries.
3. Index on `(status)` for DLQ and monitoring queries.

#### Q35: How does the system handle schema migrations in production?
**Answer:** Through versioned database migration tools like Flyway or Liquibase, ensuring schema changes are deterministic, audited, and automated in CI/CD pipelines instead of Hibernate `ddl-auto: update`.

#### Q36: Why are line items stored in a separate `document_items` table?
**Answer:** Normalization (1st and 2nd normal forms): allows arbitrary numbers of items per document, individual SKU lookups, line-item tax calculations, and independent aggregation.

#### Q37: What is the purpose of the `document_events` table?
**Answer:** It acts as an audit ledger. Every state transition writes an immutable event recording `previous_status`, `new_status`, timestamp, and payload for compliance and observability.

#### Q38: How does PostgreSQL handle timezone storage in FlowBridge?
**Answer:** All temporal columns use `TIMESTAMPTZ` (UTC storage in PostgreSQL), ensuring unambiguous time calculations across multiple international trading partner timezones.

#### Q39: What connection pool does Spring Boot 3 use by default and how is it tuned?
**Answer:** HikariCP. Key tuning parameters include `maximumPoolSize` (typically `cpu_cores * 2 + disk_spindle_count`), `minimumIdle`, `idleTimeout`, and `connectionTimeout`.

#### Q40: What happens if a database constraint check fails during a status update?
**Answer:** The Spring `@Transactional` context rolls back, the entity remains unchanged, an error is logged, and the message is rejected to trigger dead-lettering.

---

### Category 5: Business Logic, 3-Way PO Matching & Fraud Protection (Q41–Q50)

#### Q41: What is "3-Way Purchase Order Matching"?
**Answer:** An enterprise accounting verification process ensuring that the line items, quantities, and monetary totals on an Invoice match the corresponding Purchase Order and Goods Receipt before payment is approved.

#### Q42: How does `InvoiceProcessor` implement PO verification?
**Answer:** It extracts `poReference`, queries `documents` for an existing `ORDER` with that reference, checks that the PO exists, and ensures the PO is in an active status (not `DECLINED`, `VALIDATION_FAILED`, or closed).

#### Q43: What fraud protection check is implemented for Credit Notes?
**Answer:** `CreditNoteProcessor` verifies the `originalInvoiceReference`. If the Credit Note amount exceeds the original Invoice amount, validation fails with an over-credit fraud error.

#### Q44: Which design pattern is used to handle different document validations?
**Answer:** The **Strategy Pattern** via `DocumentProcessor` interface and `DocumentProcessorFactory`, decoupling `InvoiceProcessor`, `OrderProcessor`, and `CreditNoteProcessor` into isolated components.

#### Q45: How does `DocumentProcessorFactory` select the correct processor?
**Answer:** It injects all `DocumentProcessor` Spring beans into a map keyed by `DocumentType`, delegating validation dynamically at runtime: `processorMap.get(docType)`.

#### Q46: What happens if a client submits an unsupported document type?
**Answer:** `DocumentType.valueOf()` throws an exception, and the document immediately transitions to `VALIDATION_FAILED` with the reason recorded in the audit event log.

#### Q47: Can an enterprise submit an invoice without a PO reference?
**Answer:** Yes, if business rules permit non-PO invoices; however, if `poReference` is provided, strict verification is triggered automatically.

#### Q48: How are validation errors communicated back to the user?
**Answer:** Stored in `document_events.payload` and surfaced via `GET /api/v1/documents/{id}/status` as `failureReason` in the JSON response.

#### Q49: Why should business validation logic be in `processing-service` rather than `api-service`?
**Answer:** Keeps the API gateway fast, lightweight, and stateless. Heavy database queries and business rule processing occur asynchronously in the worker service without impacting ingestion throughput.

#### Q50: How would you add a new document type (e.g., Shipping Notice)?
**Answer:** Add `SHIPPING_NOTICE` to `DocumentType` enum, implement a new `ShippingNoticeProcessor implements DocumentProcessor`, register it as a Spring `@Component`, and the factory automatically picks it up.

---

### Category 6: State Machine Engine & Audit Event Logging (Q51–Q60)

#### Q51: What are the 6 primary sequential states of a document?
**Answer:**
1. `RECEIVED`
2. `VALIDATING`
3. `VALIDATED`
4. `PROCESSING`
5. `DELIVERING`
6. `DELIVERED`

#### Q52: What are the post-delivery interactive workflow states?
**Answer:**
- `OPENED` (Document viewed by receiver)
- `ACCEPTED` (Document approved and digitally signed)
- `DECLINED` (Document rejected; terminal state)
- `CHANGE_REQUESTED` (Revision requested by receiver)
- `REVISION_ACCEPTED` (Proposed changes agreed by sender)

#### Q53: Can a document take new actions after being marked `DECLINED`?
**Answer:** No. Once `DECLINED`, the workflow is permanently closed; any further action requests throw an `IllegalArgumentException`.

#### Q54: What prevents a user from accepting their own change request?
**Answer:** Workflow validation in `DocumentService.processDocumentAction`: if the document is in `CHANGE_REQUESTED`, the user who requested the change cannot accept it—only the counter-party can respond.

#### Q55: What digital signature information is captured when a document is `ACCEPTED`?
**Answer:** `signed_by` (signer's name), `signer_role` (authorized title), `signature_data` (generated signature token `SIG-XXXXXX-ENTERPRISE`), and `action_timestamp`.

#### Q56: How does the finite state machine record state transitions?
**Answer:** Through `updateDocumentState()`, which updates `documents.status` and atomically writes a new record to `document_events` containing previous state, new state, and payload.

#### Q57: Why is the audit log stored in a separate table instead of a JSON column in `documents`?
**Answer:** Enables simple time-series ordering (`ORDER BY created_at ASC`), prevents row-lock contention on the primary document table, and scales cleanly as history grows.

#### Q58: What is the terminal state if partner delivery fails after maximum retries?
**Answer:** `DELIVERY_FAILED`. The document is quarantined to the Dead-Letter Queue.

#### Q59: Can an administrator manually reprocess a `VALIDATION_FAILED` document?
**Answer:** Yes, via the DLQ reprocessing endpoint, which resets the workflow and triggers the validation engine again.

#### Q60: How does the state machine handle idempotent state transitions?
**Answer:** If an action requests a transition to the state the document is already in, the system either performs a no-op or validates that the transition is valid according to business rules.

---

### Category 7: Fault Tolerance, Idempotency & Dead-Letter Queue (DLQ) (Q61–Q70)

#### Q61: What is an "Idempotent" delivery attempt?
**Answer:** An operation that produces the exact same outcome even if executed multiple times. In FlowBridge, redelivering the same document to a partner does not create duplicate orders on their end.

#### Q62: How does `delivery-service` enforce delivery idempotency?
**Answer:** By generating a unique `idempotency_key` stored in `delivery_attempts` with a unique database constraint (`uk_idempotency_key`). If the same key is attempted, the database rejects the duplicate.

#### Q63: What retry policy is implemented in `delivery-service`?
**Answer:** Bounded exponential backoff: maximum 3 retries, starting at 1000ms with a 2x multiplier (1s, 2s, 4s).

#### Q64: What is the difference between transient and non-transient errors?
**Answer:**
- **Transient error:** Temporary network timeout or HTTP 503; resolved by retrying.
- **Non-transient error:** HTTP 400 Bad Request or schema invalidity; retrying will never succeed, so the message goes directly to DLQ.

#### Q65: What happens when a message arrives in `document.dlq`?
**Answer:** It sits safely in the queue without consuming worker CPU, preventing queue blocking, while administrators inspect its payload and root cause.

#### Q66: What endpoints exist for DLQ inspection and remediation?
**Answer:**
- `GET /api/v1/dead-letter/documents`: Lists all quarantined documents.
- `POST /api/v1/dead-letter/reprocess/{documentId}`: Re-injects the document into the ingestion queue.

#### Q67: What is the "Outbox Pattern" and why is it relevant here?
**Answer:** A pattern where database writes and message queue publishes are executed atomically by writing outbound messages to an outbox table in the same DB transaction, preventing the scenario where DB commits but message publishing fails.

#### Q68: How do you handle partner API rate limits (HTTP 429)?
**Answer:** Respect the `Retry-After` header returned by the partner, delay execution using RabbitMQ delayed message exchanges, or pause consumer threads.

#### Q69: What is a poison pill message in RabbitMQ?
**Answer:** A message whose content causes the consumer to crash or throw an unhandled exception every time it is read; without a DLQ and retry limit, it would be requeued infinitely.

#### Q70: How does FlowBridge test fault tolerance automatically?
**Answer:** Through automated Mock Partner endpoints (`MockPartnerController`) that can be configured to return HTTP 500, simulating network failures and verifying DLQ routing.

---

### Category 8: Enterprise Security, JWT & Multi-Tenancy (Q71–Q80)

#### Q71: How is authentication handled in FlowBridge?
**Answer:** Stateless JSON Web Tokens (JWT). Users authenticate at `/api/v1/auth/login` and receive a signed JWT token valid for 24 hours, passed in the `Authorization: Bearer <token>` header.

#### Q72: What algorithm signs the JWT tokens?
**Answer:** HMAC-SHA256 (`HS256`) using a 256-bit secret key configured in `application.yml`.

#### Q73: How is Multi-Tenancy enforced at the API layer?
**Answer:** In `validateEnterpriseAccess()`: the authenticated user's `enterprise_name` must match either `sender_id` or `receiver_id`. If neither matches, an HTTP 403 Forbidden is thrown.

#### Q74: Where does the JWT validation occur in Spring Security?
**Answer:** In a custom `JwtAuthenticationFilter` placed before `UsernamePasswordAuthenticationFilter` in the Spring Security filter chain.

#### Q75: How are passwords stored securely?
**Answer:** Hashed using `BCryptPasswordEncoder` with an internal salt, preventing rainbow table attacks.

#### Q76: What endpoints are public vs protected?
**Answer:**
- **Public:** `/api/v1/auth/**`, `/swagger-ui/**`, `/v3/api-docs/**`, `/actuator/**`.
- **Protected:** `/api/v1/documents/**`, `/api/v1/dead-letter/**`.

#### Q77: What happens when a JWT token expires?
**Answer:** `JwtTokenProvider.validateToken()` throws an `ExpiredJwtException`, and the filter chain rejects the request with HTTP 401 Unauthorized.

#### Q78: Why use stateless JWT over stateful HTTP sessions?
**Answer:** Microservices and API gateways scale horizontally without needing shared sticky sessions, distributed session caches (like Redis), or session affinity.

#### Q79: How do you prevent cross-site scripting (XSS) and cross-site request forgery (CSRF)?
**Answer:** CSRF is disabled because APIs are stateless with Bearer tokens; XSS is mitigated via sanitized JSON serialization and React's built-in JSX escaping.

#### Q80: What is Role-Based Access Control (RBAC) in FlowBridge?
**Answer:** User roles (`ROLE_USER`, `ROLE_ADMIN`) are stored in the database, embedded into JWT claims, and enforced using Spring Security's `@PreAuthorize` or `requestMatchers()`.

---

### Category 9: Observability, Metrics & Performance (Micrometer/Prometheus) (Q81–Q90)

#### Q81: What observability framework is integrated into FlowBridge?
**Answer:** Spring Boot Actuator paired with `micrometer-registry-prometheus`.

#### Q82: Where can Prometheus scrape application metrics?
**Answer:** At `GET /actuator/prometheus` on each microservice port (8081, 8082, 8083).

#### Q83: What latency percentiles are tracked and why?
**Answer:** **p50** (median), **p95**, and **p99**. Average response time masks tail latency spikes; p95 and p99 reveal the worst-case latency experienced by users during peak loads.

#### Q84: How are percentile metrics enabled in Spring Boot `application.yml`?
**Answer:**
```yaml
management:
  metrics:
    distribution:
      percentiles:
        http.server.requests: 0.50, 0.95, 0.99
      percentiles-histogram:
        http.server.requests: true
```

#### Q85: What key Prometheus metrics would you alert on in production?
**Answer:**
1. `http_server_requests_seconds{quantile="0.99"} > 1.0` (p99 latency breach)
2. `rabbitmq_queue_messages{queue="document.dlq"} > 0` (quarantined messages detected)
3. `jvm_memory_used_bytes / jvm_memory_max_bytes > 0.85` (memory exhaustion warning)

#### Q86: What is the difference between Actuator `/health` and `/metrics`?
**Answer:** `/health` returns liveness/readiness status (UP/DOWN) for container orchestrators; `/metrics` exposes internal dimensional runtime measurements.

#### Q87: How do you correlate logs across microservices?
**Answer:** By generating a `correlationId` (or `X-Correlation-ID` header) at `api-service`, propagating it through RabbitMQ message headers and gRPC metadata, and logging it via SLF4J MDC (Mapped Diagnostic Context).

#### Q88: What is the health check endpoint used by Docker/Kubernetes?
**Answer:** `/actuator/health`, which verifies database connectivity, RabbitMQ broker availability, and disk space.

#### Q89: How does the React UI achieve live updates without overloading the server?
**Answer:** By utilizing native browser event broadcasting (`localStorage` / `BroadcastChannel` events) to sync open tabs locally, paired with targeted status polling.

#### Q90: How does FlowBridge monitor RabbitMQ queue depth?
**Answer:** Either via the RabbitMQ Management API (`http://localhost:15672/api/queues`) or Prometheus RabbitMQ Exporter tracking `rabbitmq_queue_messages`.

---

### Category 10: Containerization, DevOps, Testing & Production Edge Cases (Q91–Q100)

#### Q91: What containers are configured in `docker-compose.yml`?
**Answer:**
1. `postgres:15-alpine` (Database, Port 5432)
2. `rabbitmq:3.12-management-alpine` (Message broker, Ports 5672, 15672)
3. `api-service` (Spring Boot, Port 8081)
4. `processing-service` (Spring Boot, Ports 8082, 9090)
5. `delivery-service` (Spring Boot, Port 8083)

#### Q92: What healthchecks are defined in `docker-compose.yml`?
**Answer:**
- **Postgres:** `pg_isready -U flowuser -d flowbridge`
- **RabbitMQ:** `rabbitmq-diagnostics -q ping`
- Services declare `depends_on: condition: service_healthy` to prevent premature startup.

#### Q93: How do you ensure reproducible builds in CI/CD?
**Answer:** By using the Maven Wrapper (`mvnw`), specifying exact dependency versions, and utilizing multi-stage Docker builds.

#### Q94: What is a multi-stage Dockerfile and why use it?
**Answer:** A build pattern where Stage 1 uses a full Maven/JDK image to compile code, and Stage 2 copies only the compiled `.jar` into a minimal JRE Alpine image, reducing image size from ~800MB to ~150MB.

#### Q95: How would you test asynchronous message consumers in integration tests?
**Answer:** Using **Testcontainers** to spin up an ephemeral RabbitMQ container, publishing a test message, and asserting database state transitions using `Awaitility`.

#### Q96: What happens during a network partition (Split-Brain) between services and RabbitMQ?
**Answer:** Consumers disconnect, buffered messages remain safe on the durable RabbitMQ broker, and Spring AMQP's `CachingConnectionFactory` automatically retries connection recovery with exponential backoff.

#### Q97: How does FlowBridge handle database connection pool exhaustion?
**Answer:** HikariCP queues requests up to `connectionTimeout` (default 30s); if no connection frees up, a `SQLTransientConnectionException` is thrown, transaction rolls back, and the message is retried.

#### Q98: How do you deploy FlowBridge to Kubernetes?
**Answer:** Deploy PostgreSQL and RabbitMQ as `StatefulSets` with `PersistentVolumeClaims`, deploy microservices as `Deployments` with `HorizontalPodAutoscalers` (HPA), expose internal ports via `ClusterIP`, and route external traffic using an `Ingress Controller`.

#### Q99: What Kubernetes probes should be configured for FlowBridge?
**Answer:**
- **Liveness Probe:** `/actuator/health/liveness` (restarts container if deadlocked).
- **Readiness Probe:** `/actuator/health/readiness` (routes traffic only when DB and broker connections are ready).

#### Q100: If you had 3 more months to work on FlowBridge, what would you add?
**Answer:**
1. **OpenTelemetry & Jaeger** for end-to-end distributed trace visualization across REST, gRPC, and RabbitMQ.
2. **KEDA (Kubernetes Event-driven Autoscaling)** to autoscale `processing-service` pods dynamically based on RabbitMQ queue depth.
3. **Outbox Pattern with Debezium CDC** (Change Data Capture) for atomic dual-writes without two-phase commit overhead.
