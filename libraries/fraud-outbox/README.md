# Reusable outbox — Person A

`fraud-outbox` is a plain Java library for producers with a Spring-managed PostgreSQL transaction. It contains no servlet/JWT code, shared business DTOs or automatic schema/topology declarations. It is separate from B's `fraud-common-core` and the unassigned common-web transfer.

## Producer integration

Add `ma.antifraud:fraud-outbox:0.1.0-SNAPSHOT` to the producer's dependencies. Build/install it from the root Maven wrapper when integrating into a separate checkout:

```bash
./mvnw -pl libraries/fraud-outbox -am install -DskipTests
```

Copy [the schema](src/main/resources/outbox/schema.sql) into the producer's own Flyway migration. Risk already has this table in V1 and adds the retention index in V3. The library intentionally has no auto-discovered Flyway migrations.

Create an `OutboxWriter` bean using the same `JdbcTemplate`/data source as the producer's transaction and a Jackson 3 `JsonMapper`. Call `write(new OutboxEvent(...))` inside the business transaction:

```java
@Transactional
public void performBusinessChange(...) {
    // Save the business data first, using this service's database.
    outbox.write(new OutboxEvent(UUID.randomUUID(), "customer.created",
        "CustomerCreated", 1, Instant.now(), traceId, payload));
}
```

The example event type is illustrative; agree C05 with B before use. Type and routing key are separate arguments, so this library does not enforce the risk slice's provisional convention. The envelope uses `event_id`, `type`, `schema_version`, `occurred_at`, `trace_id` and `payload`. Null payload values are preserved. Payload validation/allowlisting belongs to the producer; never include names, emails, credentials or raw features.

The writer fails outside an active writable transaction for its data source. It does not start a transaction or publish to RabbitMQ. Its insert rolls back with the business change.

## Relay integration

Create a dedicated `CachingConnectionFactory` with required credentials, a bounded connection/channel-RPC timeout and the service's vhost. Create `RabbitConfirmedPublisher(factory, exchange, confirmTimeout)`; it enables correlated publisher confirmations and mandatory returns. Close the factory at application shutdown. Create `OutboxRelay` with the producer's JDBC template/transaction manager, publisher, meter registry, batch size and transaction timeout. Schedule `relayBatch()` with a fixed delay; catch database failures so subsequent polls can retry.

The relay locks a pending batch using `FOR UPDATE SKIP LOCKED`. Competing replicas skip those rows. It sends persistent JSON with AMQP `messageId` equal to the stored event UUID and no Java type header. It marks a row published only after a positive confirm with no mandatory return. The stored JSON/event ID survives every attempt; each attempt uses a separate in-memory correlation ID to avoid confusion with late confirms.

The constructor overload with a final `List<String> routingKeys` restricts publication to exact routing keys. Filtering happens in SQL before the batch limit and row locks, so older excluded events cannot block the selected route. Excluded rows remain pending and are still included in `outbox_pending_events`; no payloads or IDs are changed. Empty lists preserve unrestricted behavior for existing callers. Blank keys and wildcard keys are rejected. Risk binds this list from comma-separated `OUTBOX_ROUTING_KEYS`; root Compose enables the five risk event types with durable consumer bindings. B’s auth and customer producers use the same confirmed publisher through an updatable view over their existing outboxes.

On an unconfirmed/returned publication, the relay stops that batch, commits earlier confirmed markers, and leaves the failed row and remaining rows pending for the next poll. On a database error the whole batch transaction rolls back. A crash or database failure after broker acceptance may redeliver an event: consumers must deduplicate by `event_id`. There is no exactly-once or global-order guarantee. A permanently unroutable oldest event can impede progress; repair its binding/contract and monitor the backlog rather than deleting it.

The confirm wait is bounded; connection/channel setup has its separate budget. Size the database transaction timeout for the whole batch, including connection and confirmation waits. These are development settings until measured. A publisher confirm proves broker acceptance/routing, not completion by every consumer or presence of every intended queue.

The library does not create exchanges, queues or bindings and does not require configure permission. Deployment must provision the durable topology and producer publish permissions. Only the integration tests declare randomly named test topology.

## Retention and metrics

`purgePublishedBefore(cutoff)` removes at most one batch of rows whose **publication time** is older than the cutoff. Pending rows are never removed, even if old. Schedule cleanup only after C15 retention is agreed.

- `outbox_pending_events`: current committed pending-row count; NaN if the database is unavailable.
- `outbox_publish_failures_total`: Prometheus counter for unconfirmed publication attempts (Micrometer name `outbox_publish_failures`). Database/commit failures are logged by the host scheduler.

Register one relay/meter set per producer application. Risk's [configuration](../../services/risk-management-service/src/main/resources/application.yml) defaults publishing and cleanup to off outside Compose. Root Compose enables filtered review publication and pins cleanup off to preserve records for future audit replay. No handoff into B's services is claimed until B integrates and verifies it.

## Focused checks

The three PostgreSQL checks use `TEST_RISK_DB_URL`, `TEST_RISK_DB_USER`, `TEST_RISK_DB_PASSWORD` and isolated `outbox_check_*` schemas. They verify transaction enforcement, rollback, concurrent relays, failure/recovery, redelivery with unchanged IDs, metrics, published-only retention and filtered delivery past older excluded events. They drop only their own schemas.

The RabbitMQ check additionally uses `TEST_RABBIT_HOST`, `TEST_RABBIT_PORT` (default 5672), `TEST_RABBIT_USER`, `TEST_RABBIT_PASSWORD`, and `TEST_RABBIT_VHOST` (default `fraud`). It creates/deletes random test exchanges/queues, so use a development vhost and a test account with configure/read/write permissions. Risk adds one optional combined check of the enabled scheduler publishing real assessment events. Without these environment variables the relevant checks skip.

```bash
# Supply the TEST_RISK_DB_* and TEST_RABBIT_* variables through your local environment.
./mvnw verify
```

References: [Spring AMQP confirms and returns](https://docs.spring.io/spring-amqp/reference/amqp/template.html), [RabbitMQ acknowledgement and return ordering](https://www.rabbitmq.com/docs/confirms).
