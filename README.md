# E-Commerce Payments API

[![CI](https://github.com/HuuPhu-Nguyen/EcommerceAPI/actions/workflows/ci.yml/badge.svg)](https://github.com/HuuPhu-Nguyen/EcommerceAPI/actions/workflows/ci.yml)

A checkout and payments API built with Java 21, Spring Boot 4 and PostgreSQL. Customers sign in through Keycloak, fill a cart, check out, pay through a fake provider or Stripe's sandbox, and look up their orders and payments. Payments and refunds are idempotent, each successful one posts balanced entries to an append-only ledger, sensitive actions write a tamper-evident audit event, and a reconciliation job checks that it all adds up.

The project uses an e-commerce checkout to work through the problems that matter when software moves money: preventing duplicate charges, preserving money-movement history, enforcing object-level authorization, detecting audit tampering, and proving transaction behavior with tests.

## How Payments Stay Correct

- **Idempotent requests.** Payments and refunds require an `Idempotency-Key`, scoped to the customer and operation and stored in PostgreSQL with a hash of the request body. A retry with the same key and body gets the original response and never a second charge. The same key with a different body gets `409 Conflict`.
- **Unclear provider answers are not failures.** Only a clear rejection from the provider counts as a failure. After a timeout, a server error or an unreadable answer, the outcome is unknown, and no second charge is allowed until a webhook or reconciliation finds out what happened. Refunds follow the same rule: one that definitely failed can be retried with a new key, but not while another refund for the payment is pending, unknown or done.
- **Provider success survives local failures.** A provider success is saved before the ledger and audit writes. If those fail, recovery completes them without calling the provider again.
- **Append-only ledger.** Captures and refunds post balanced entries, and corrections are reversals. Database triggers reject updates and deletes.
- **Tamper-evident audit log.** Each event stores the previous event's hash and an HMAC signature. `GET /audit/events/verification` reports the first broken event.
- **Reconciliation.** It checks that ledger transactions balance, that every successful payment and refund has its ledger entries, and that nothing is orphaned, and it resolves unknown provider outcomes. A PostgreSQL advisory lock allows one run at a time across instances.
- **Stock.** Stock is reserved atomically at checkout and returned exactly once when an order stays unpaid for 30 minutes or is refunded.

## Security

- OAuth2 resource server: tokens must come from the configured issuer, carry the API audience, and come from an allowed authorized party (`azp`).
- Endpoints check roles and scopes, for example `ROLE_CUSTOMER` with `payment:create`. Customer data is matched on the token's subject, not on username or email.
- Payment, refund, webhook and profile routes are rate-limited, and write endpoints reject oversized bodies. Production requires a Redis-backed or gateway-backed limiter.
- Stripe webhooks are signature-verified. Swagger is off in production by default, and operational Actuator endpoints require `ROLE_OPS`.

The [threat model](docs/threat-model.md) covers assets, threats and residual risks.

## Architecture

```mermaid
flowchart LR
    Client[Customer / Admin / Auditor] --> API[Spring Boot API]
    API --> Security[Spring Security Resource Server]
    Security --> Keycloak[Keycloak realm]
    API --> Checkout[Checkout module]
    API --> Payment[Payment module]
    API --> Ledger[Ledger module]
    API --> Audit[Audit module]
    API --> Reconciliation[Reconciliation module]
    Checkout --> Inventory[Inventory reservation]
    Checkout --> Outbox[Transactional outbox]
    Payment --> Provider[Payment provider: fake / Stripe]
    Payment --> Ledger
    Payment --> Audit
    Reconciliation --> Ledger
    Reconciliation --> Payment
    Reconciliation --> Audit
    API --> PostgreSQL[(PostgreSQL)]
    Inventory --> PostgreSQL
    Ledger --> PostgreSQL
    Audit --> PostgreSQL
    Outbox --> SSE[SSE stock stream]
```

The code is a modular monolith under `com.phu.ecommerceapi`. Modules follow an `api` / `application` / `domain` / `infrastructure` layout. ArchUnit tests enforce the layering and fail if modules depend on each other in a loop or one module uses another's database code ([ADR 0010](docs/adr/0010-modules-refer-to-each-other-by-id.md)). Business rules, such as when a payment or refund may start, live in `domain` classes with plain unit tests; the database adapters only load, lock and save ([ADR 0009](docs/adr/0009-business-rules-and-interfaces.md)).

- `identity`: current-user resolution, role and scope expressions, OAuth2 integration.
- `customer`: customer profiles and ownership mapping.
- `catalog`: product browsing and admin product management.
- `cart` and `checkout`: the cart workflow and atomic inventory reservation. Checkout re-checks that products are still sellable and that currencies match.
- `order`: order state and lifecycle, including expiring unpaid orders.
- `payment`: idempotency, the provider port, payment attempts, refunds and webhooks.
- `ledger`: immutable accounting-style records for money movement.
- `audit`: audit event persistence and hash-chain verification.
- `outbox` and `inventory`: reliable stock events and Server-Sent Events broadcasting.
- `reconciliation`: consistency checks across payment, refund and ledger data.

Design decisions are recorded as [architecture decision records](docs/adr).

## Running Locally

You need Java 21 or newer and Docker.

```powershell
docker compose up -d postgres keycloak
$env:SPRING_PROFILES_ACTIVE = "local"
.\mvnw.cmd spring-boot:run
```

- API: `http://localhost:8080`, with Swagger UI at `/swagger-ui.html` and the OpenAPI document at `/v3/api-docs`
- Keycloak: `http://localhost:8081`
- PostgreSQL: `localhost:5433`

The local profile uses the fake payment provider and loads demo data: a customer profile matching the Keycloak demo customer, and two products with stock. `compose.yaml` is for local use only: it runs Keycloak in development mode with placeholder credentials. Demo users:

| User | Password | Purpose |
| --- | --- | --- |
| `customer@example.com` | `customer-password` | Cart, checkout, payments, refunds |
| `admin@example.com` | `admin-password` | Product administration, reconciliation runs |
| `auditor@example.com` | `auditor-password` | Audit, ledger and reconciliation reads |

The [demo walkthrough](docs/demo.md) covers a purchase, a replayed payment, a refund, the order and payment lookups, and the audit and reconciliation checks, plus an optional Stripe sandbox run. The [Keycloak guide](docs/local-keycloak.md) shows how to get tokens.

## Tests

```powershell
.\mvnw.cmd verify
```

This runs the unit, security and integration tests against PostgreSQL in Testcontainers (Docker must be running), the ArchUnit rules, Checkstyle, and an 80% line-coverage gate. Concurrency tests cover duplicate and concurrent payments, refunds and webhooks: one provider call per order, and no duplicate ledger entries.

CI runs the same build on pushes and pull requests to `main`, plus CodeQL, Gitleaks, a CycloneDX SBOM, and a Docker image build with a Trivy scan. GitHub Actions are pinned to commit SHAs, and container images to digests.

## Deployment

The Docker image runs as a non-root user with the `prod` profile and refuses to start with the `local` profile. It runs Flyway migrations at startup and validates the schema. Configuration comes from environment variables, and [`.env.example`](.env.example) has local placeholders. A real deployment would also need platform controls that this repository does not provide, such as TLS termination, a WAF, secrets management, backups and monitoring.

The [operations guide](docs/operations.md) covers configuration, payment providers, rate limiting, the production container and image updates.

## Documentation

- [Architecture decision records](docs/adr)
- [Threat model](docs/threat-model.md)
- [Operations guide](docs/operations.md)
- [Demo walkthrough](docs/demo.md)
- [Local Keycloak setup](docs/local-keycloak.md)
