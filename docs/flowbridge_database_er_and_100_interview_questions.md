# FlowBridge: Architecture, Database ER Model & 100 Interview Questions

This document provides an exhaustive, production-grade technical reference for the **FlowBridge** enterprise B2B document processing and integration platform. It is split into two major sections:
1. **Database Architecture & Entity-Relationship (ER) Model** (Mermaid diagram, physical table definitions, constraints, indexes, and architectural rationale).
2. **100 Senior Engineering Interview Questions & Direct Answers** (10 categories covering Architecture, RabbitMQ, gRPC, PostgreSQL, Business Rules, State Machines, Resilience/DLQ, Security, Observability, and DevOps).

---

## 🏛 Section 1: Database Architecture & Entity-Relationship (ER) Model

### 1.1 Complete Entity-Relationship (ER) Diagram

```mermaid
erDiagram
    USERS ||--o{ DOCUMENTS : "initiates (as sender)"
    USERS ||--o{ DOCUMENTS : "receives (as receiver)"
    DOCUMENTS ||--|{ DOCUMENT_ITEMS : "contains"
    DOCUMENTS ||--o{ DOCUMENT_EVENTS : "records"
    DOCUMENTS ||--o{ DELIVERY_ATTEMPTS : "dispatches"
    PARTNERS ||--o{ DELIVERY_ATTEMPTS : "receives"

    USERS {
        VARCHAR(64) id PK
        VARCHAR(100) email UK "Unique login identifier"
        VARCHAR(150) enterprise_name UK "Enterprise legal entity name"
        VARCHAR(255) password "BCrypt hashed credential"
        VARCHAR(50) role "ROLE_USER, ROLE_ADMIN"
        TIMESTAMPTZ created_at
    }

    DOCUMENTS {
        VARCHAR(64) id PK "DOC-XXXXXX tracking ID"
        VARCHAR(100) external_reference "Client invoice/order reference"
        VARCHAR(50) document_type "INVOICE, ORDER, CREDIT_NOTE"
        VARCHAR(100) sender_id FK "References users.enterprise_name"
        VARCHAR(100) receiver_id FK "References users.enterprise_name"
        NUMERIC(15_2) amount "Total transaction monetary amount"
        VARCHAR(50) status "RECEIVED, VALIDATING, DELIVERED, etc."
        VARCHAR(50) issue_date
        VARCHAR(50) due_date
        VARCHAR(10) currency "ISO 4217 (USD, EUR, etc.)"
        NUMERIC(15_2) subtotal
        NUMERIC(15_2) tax_amount
        NUMERIC(15_2) discount
        VARCHAR(1000) notes
        VARCHAR(100) sender_tax_id
        VARCHAR(300) sender_address
        VARCHAR(100) recipient_tax_id
        VARCHAR(300) recipient_address
        VARCHAR(100) payment_terms "NET30, NET60, etc."
        VARCHAR(50) payment_status
        VARCHAR(200) accepted_payment_methods
        VARCHAR(100) po_reference "Order cross-reference for 3-way match"
        VARCHAR(100) delivery_window
        VARCHAR(100) shipping_method
        VARCHAR(100) requested_by
        VARCHAR(50) approval_status
        VARCHAR(100) original_invoice_reference "For Credit Note validation"
        VARCHAR(100) reason_code
        VARCHAR(100) refund_impact
        VARCHAR(200) signature_data "Cryptographic digital seal"
        VARCHAR(100) signed_by
        VARCHAR(100) signer_role
        VARCHAR(1000) action_comments
        TIMESTAMPTZ action_timestamp
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
        BIGINT version "Optimistic locking field"
    }

    DOCUMENT_ITEMS {
        VARCHAR(64) id PK "ITM-XXXXXX identifier"
        VARCHAR(64) document_id FK "Cascade-deleted parent doc"
        VARCHAR(100) item_sku "Stock keeping unit"
        VARCHAR(200) item_name "Product/service name"
        VARCHAR(500) description
        NUMERIC(12_2) quantity "Item count or service units"
        NUMERIC(12_2) unit_price "Price per unit"
        NUMERIC(5_2) tax_rate "Percentage (e.g. 10.00)"
        NUMERIC(15_2) line_total "quantity * unit_price * tax"
    }

    DOCUMENT_EVENTS {
        VARCHAR(64) id PK "EVT-XXXXXX sequential audit ID"
        VARCHAR(64) document_id FK "Target document"
        VARCHAR(50) event_type "DOCUMENT_RECEIVED, VALIDATION_PASSED, etc."
        VARCHAR(50) previous_status "State before transition"
        VARCHAR(50) new_status "State after transition"
        TEXT payload "Diagnostic JSON / failure details"
        TIMESTAMPTZ created_at "Immutable transition timestamp"
    }

    PARTNERS {
        VARCHAR(64) id PK "PRT-XXXXXX identifier"
        VARCHAR(100) partner_code UK "Unique routing code (e.g. PARTNER_A)"
        VARCHAR(255) name "External trading network name"
        VARCHAR(50) adapter_type "REST, SOAP, AS2, EDI"
        VARCHAR(255) endpoint_url "Target API delivery gateway"
        BOOLEAN active "Partner operational status"
    }

    DELIVERY_ATTEMPTS {
        VARCHAR(64) id PK "ATT-XXXXXX identifier"
        VARCHAR(64) document_id "Target document"
        VARCHAR(128) idempotency_key UK "Unique hash preventing duplicate delivery"
        VARCHAR(64) partner_id FK "Target partner"
        INT attempt_number "Retry counter (1, 2, 3)"
        VARCHAR(50) status "SUCCESS, FAILED, RETRY_PENDING"
        INT response_code "HTTP / Protocol status code"
        TEXT error_message "Diagnostic failure log"
        TIMESTAMPTZ attempted_at
    }
```

---

### 1.2 Physical Database Tables & Technical Schema Breakdown

#### Table 1: `users`
Represents verified enterprise trading entities participating in the business network.
- **`id`** (`VARCHAR(64)`, PK): Unique surrogate identifier (UUID).
- **`email`** (`VARCHAR(100)`, UNIQUE, NOT NULL): Corporate login identity.
- **`enterprise_name`** (`VARCHAR(150)`, UNIQUE, NOT NULL): Registered enterprise legal name (used as tenant routing identity in `sender_id` and `receiver_id`).
- **`password`** (`VARCHAR(255)`, NOT NULL): BCrypt salted hash.
- **`role`** (`VARCHAR(50)`, NOT NULL): Role for RBAC (`ROLE_USER`, `ROLE_ADMIN`).
- **`created_at`** (`TIMESTAMPTZ`, NOT NULL): Registration timestamp.

#### Table 2: `documents`
The central transactional ledger holding enterprise trade documents.
- **`id`** (`VARCHAR(64)`, PK): System-generated tracking ID (e.g., `DOC-A3F89C`).
- **`external_reference`** (`VARCHAR(100)`, NOT NULL): Vendor/buyer invoice or PO reference number.
- **`document_type`** (`VARCHAR(50)`, NOT NULL): Enum (`INVOICE`, `ORDER`, `CREDIT_NOTE`).
- **`sender_id`** (`VARCHAR(100)`, NOT NULL): References `users.enterprise_name`.
- **`receiver_id`** (`VARCHAR(100)`, NOT NULL): References `users.enterprise_name`.
- **`amount`** (`NUMERIC(15, 2)`, NOT NULL): Total transaction value (arbitrary precision to prevent floating-point rounding errors).
- **`status`** (`VARCHAR(50)`, NOT NULL): Finite state machine current state.
- **`po_reference`** (`VARCHAR(100)`): For `INVOICE`, refers to the parent `ORDER.external_reference` for 3-way matching.
- **`original_invoice_reference`** (`VARCHAR(100)`): For `CREDIT_NOTE`, refers to parent `INVOICE.external_reference` to prevent over-credit fraud.
- **`signature_data`** (`VARCHAR(200)`): Digital cryptographic acceptance proof generated upon receiver approval.
- **`version`** (`BIGINT`, NOT NULL): Optimistic locking revision counter managed by Hibernate to prevent race conditions during concurrent updates.
- **`created_at` / `updated_at`** (`TIMESTAMPTZ`, NOT NULL): Creation and last update timestamps.

#### Table 3: `document_items`
Individual line items itemizing products, services, taxes, and sub-totals.
- **`id`** (`VARCHAR(64)`, PK): Line item identifier (`ITM-XXXXXX`).
- **`document_id`** (`VARCHAR(64)`, NOT NULL): Foreign key referencing `documents(id)` with `ON DELETE CASCADE`.
- **`item_sku`** (`VARCHAR(100)`): Stock Keeping Unit or catalog product code.
- **`item_name`** (`VARCHAR(200)`, NOT NULL): Product or service label.
- **`quantity`** (`NUMERIC(12, 2)`, NOT NULL): Quantity ordered or billed.
- **`unit_price`** (`NUMERIC(12, 2)`, NOT NULL): Unit pricing.
- **`tax_rate`** (`NUMERIC(5, 2)`): Line tax percentage.
- **`line_total`** (`NUMERIC(15, 2)`, NOT NULL): Computed monetary total (`quantity * unit_price + tax`).

#### Table 4: `document_events`
Append-only immutable audit trail recording every state transition.
- **`id`** (`VARCHAR(64)`, PK): Event tracking ID (`EVT-XXXXXX`).
- **`document_id`** (`VARCHAR(64)`, NOT NULL): Foreign key referencing `documents(id)`.
- **`event_type`** (`VARCHAR(50)`, NOT NULL): Transition trigger (e.g., `DOCUMENT_RECEIVED`, `VALIDATION_PASSED`, `VALIDATION_FAILED`, `DOCUMENT_DELIVERED`, `DOCUMENT_ACCEPTED_AND_SIGNED`).
- **`previous_status`** (`VARCHAR(50)`): Pre-transition state.
- **`new_status`** (`VARCHAR(50)`, NOT NULL): Post-transition state.
- **`payload`** (`TEXT`): Diagnostic metadata, validation failure reasons, or action signatures.
- **`created_at`** (`TIMESTAMPTZ`, NOT NULL): Exact event occurrence timestamp.

#### Table 5: `partners`
Registry of external B2B trading partners and their integration adapters.
- **`id`** (`VARCHAR(64)`, PK): Partner identifier.
- **`partner_code`** (`VARCHAR(100)`, UNIQUE, NOT NULL): Routing code matching receiver enterprise.
- **`name`** (`VARCHAR(255)`, NOT NULL): Partner company display name.
- **`adapter_type`** (`VARCHAR(50)`, NOT NULL): Integration strategy (`REST`, `SOAP`, `AS2`).
- **`endpoint_url`** (`VARCHAR(255)`, NOT NULL): Webhook or dispatch URL.
- **`active`** (`BOOLEAN`, NOT NULL, DEFAULT TRUE): Operational toggle.

#### Table 6: `delivery_attempts`
Idempotent delivery log ensuring at-least-once delivery without duplicate remote side-effects.
- **`id`** (`VARCHAR(64)`, PK): Attempt record identifier (`ATT-XXXXXX`).
- **`document_id`** (`VARCHAR(64)`, NOT NULL): Reference to document dispatched.
- **`idempotency_key`** (`VARCHAR(128)`, UNIQUE, NOT NULL): Deterministic SHA-256 hash `hash(document_id + partner_id + attempt_number)`.
- **`partner_id`** (`VARCHAR(64)`, NOT NULL): Foreign key to `partners(id)`.
- **`attempt_number`** (`INT`, NOT NULL): Current retry count (1..3).
- **`status`** (`VARCHAR(50)`, NOT NULL): `SUCCESS` or `FAILED`.
- **`response_code`** (`INT`): HTTP response code returned by partner endpoint.
- **`error_message`** (`TEXT`): Detailed error body if delivery failed.
- **`attempted_at`** (`TIMESTAMPTZ`, NOT NULL): Timestamp of outbound dispatch.

---

### 1.3 Key Architectural Database Design Decisions

1. **Why `NUMERIC(15, 2)` instead of `DOUBLE` / `FLOAT`?**  
   Floating-point types in IEEE 754 introduce precision rounding errors (e.g., `0.1 + 0.2 = 0.30000000000000004`). In financial B2B billing, `NUMERIC` guarantees exact decimal arithmetic.
2. **Why Optimistic Locking (`version` column)?**  
   Multiple microservices (API service actions, processing worker, delivery worker) update documents asynchronously. Without `@Version`, concurrent writes would result in the lost-update anomaly.
3. **Why Append-Only Event Sourcing for `document_events`?**  
   Enterprise audits require legal non-repudiation. Instead of merely overwriting the `status` column, every transition produces an immutable event record capturing who changed what, when, and why.
4. **Why Unique `idempotency_key` on `delivery_attempts`?**  
   Network timeouts can cause message brokers to redeliver messages. The unique constraint prevents double-billing external partners if a transient network failure occurs after partner processing.

---

## 🎯 Section 2: 100 Technical Interview Questions & Direct Answers

### Category 1: High-Level Architecture & Microservices Design (Q1 - Q10)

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

### Category 2: Asynchronous Messaging & RabbitMQ Deep Dive (Q11 - Q20)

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

### Category 3: gRPC, Protocol Buffers & Inter-Service RPC (Q21 - Q30)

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

### Category 4: Database Design, Schema & PostgreSQL Modeling (Q31 - Q40)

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

### Category 5: Business Logic, 3-Way PO Matching & Fraud Protection (Q41 - Q50)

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

### Category 6: State Machine Engine & Audit Event Logging (Q51 - Q60)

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

### Category 7: Fault Tolerance, Idempotency & Dead-Letter Queue (DLQ) (Q61 - Q70)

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

### Category 8: Enterprise Security, JWT & Multi-Tenancy (Q71 - Q80)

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

### Category 9: Observability, Metrics & Performance (Micrometer/Prometheus) (Q81 - Q90)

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

### Category 10: Containerization, DevOps, Testing & Production Edge Cases (Q91 - Q100)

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
