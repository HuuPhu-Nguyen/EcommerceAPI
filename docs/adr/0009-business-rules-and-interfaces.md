# ADR 0009: Where Business Rules Live, and When to Add an Interface

## Status

Accepted.

## Context

The checks that decide whether a payment or refund may start lived in the JPA adapters, next to the queries and row locks. They could only be tested against a database, and someone reading the domain did not find them there. The webhook use cases picked HTTP status codes. Several records were field-for-field copies made only to cross a layer, and one interface had a single implementation and no caller that used it.

## Decision

- **Rules live in `domain` or `application`, and adapters only load, lock and save.** `OrderForPayment` and `PaymentForRefund` hold the facts a decision needs and say why an attempt is refused. The persistence port loads those facts, and the application service turns a refusal into a 403 (not the owner) or a 409 (any other reason).
- **A check that protects against a race runs again under the row lock.** The service checks once to fail fast, then loads the facts again through the port's `lock…` method and checks before it creates anything. The database's unique indexes stay as the last guard.
- **Controllers choose HTTP status codes.** Use cases report what happened: a webhook ends as a `ProviderWebhookOutcome`, which `WebhookHttpStatus` maps to 200, 202, 403 or 409. The exception is a request with an `Idempotency-Key`. Its status and body are saved together and replayed unchanged, so the use case returns the whole `IdempotentResponse`.
- **An interface needs a boundary.** Add one for a port to persistence or another module (`AuditEventRecorder`, `OutboxEventPublisher`), for a framework the application code should not see (`CurrentUserProvider`), or for more than one implementation (`PaymentProvider`, the rate-limit backends). Otherwise use the class.
- **Records are not copied to cross a layer.** Controllers return the application's `…Response` records, as the payment and order modules already did. Two records with the same fields stay apart only when they mean different things: the raw audit event and the masked one readers see, a cart line and an order line, or the lenient ledger reference that reconciliation uses to report bad rows instead of failing on them.

## Consequences

- The payment and refund rules have fast unit tests. Integration tests check the re-check under the lock, the 403 and 409 translation, and that a charge the ledger has not recorded yet still blocks another.
- The OpenAPI document keeps its schema names: each merged record kept the name the API already published.
- `CreatePaymentUseCase` and `CreateRefundUseCase` still pick HTTP status codes, for the replay reason above.

## Alternatives Considered

- A separate API DTO for every response, mapped field by field: rejected as the default. Each one is another copy to keep in step, and the API and application shapes are the same today. Add one when the API needs to differ.
- Rules as methods on the JPA entities: rejected. A decision needs facts from several tables, such as earlier payment attempts or refunds, and `domain` classes have no JPA dependency, so they can be tested on their own.
