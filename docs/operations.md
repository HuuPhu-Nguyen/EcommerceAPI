# Operations Guide

How the API is configured, secured, deployed and maintained. The [README](../README.md) has the overview and quick start.

## Configuration

Settings come from environment variables. [`.env.example`](../.env.example) is a placeholder template for local use, not a production environment file. Replace every secret-like value through a secret manager or deployment platform before running the `prod` profile.

Important environment variables:

- Database: `ECOMMERCE_DB_URL`, `ECOMMERCE_DB_USERNAME`, `ECOMMERCE_DB_PASSWORD`
- OAuth2: `OAUTH2_ISSUER_URI`, `OAUTH2_REQUIRED_AUDIENCE`, `OAUTH2_RESOURCE_CLIENT_ID`, `OAUTH2_ALLOWED_AUTHORIZED_PARTIES`; the local profile can also use `OAUTH2_JWK_SET_URI`
- Providers: `PAYMENT_PROVIDER_ACTIVE`, `PAYMENT_PROVIDER_ENABLED`
- Fake provider: `FAKE_PROVIDER_WEBHOOK_SECRET` when `fake` is enabled
- Stripe provider: `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `STRIPE_API_VERSION`, `STRIPE_CONNECT_TIMEOUT_MS`, `STRIPE_READ_TIMEOUT_MS` when `stripe` is enabled
- Payment idempotency recovery: `PAYMENT_IDEMPOTENCY_IN_PROGRESS_LEASE_SECONDS`
- Abuse protection: `RATE_LIMIT_ENABLED`, `RATE_LIMIT_BACKEND`, `RATE_LIMIT_WINDOW_SECONDS`, `RATE_LIMIT_SENSITIVE_REQUESTS_PER_WINDOW`, `RATE_LIMIT_WEBHOOK_REQUESTS_PER_WINDOW`, `RATE_LIMIT_PROFILE_REQUESTS_PER_WINDOW`, `RATE_LIMIT_MAX_KEYS`, `REQUEST_MAX_JSON_BODY_BYTES`, `WEBHOOK_MAX_BODY_BYTES`
- Operations: `APP_ENVIRONMENT`, `SHUTDOWN_TIMEOUT`, `LOG_STRUCTURED_FORMAT`, `OUTBOX_PROCESSING_ENABLED`, `AUDIT_HASH_VERIFICATION_BATCH_SIZE`, `RECONCILIATION_SCHEDULING_ENABLED`, `RECONCILIATION_BATCH_SIZE`, `RECONCILIATION_MAX_ISSUES_PER_RUN`, `ORDER_EXPIRY_SCHEDULING_ENABLED`, `ORDER_EXPIRY_PAYMENT_WINDOW_MINUTES`, `ORDER_EXPIRY_BATCH_SIZE`, `STOCK_STREAM_MAX_CONNECTIONS_PER_CLIENT`, `STOCK_STREAM_TIMEOUT_SECONDS`

No real card data, JWTs, private keys, or production secrets should be committed.

## Payment Providers

The fake provider is the default for local development, tests and CI. It supports USD and EUR, is deterministic, covers success, failure and timeout paths, and keeps tests independent from external accounts. CI and automated tests use fake providers, mocks, stubs, and Testcontainers; they do not require real Stripe API keys or webhook secrets.

`PAYMENT_PROVIDER_ACTIVE` picks the default provider and `PAYMENT_PROVIDER_ENABLED` lists the enabled ones. When more than one provider is enabled, payment requests should include `"provider": "fake"` or `"provider": "stripe"`. Refunds do not choose a provider; they route through the provider that captured the original payment.

The fake webhook route is registered only when `fake` is included in `PAYMENT_PROVIDER_ENABLED`. Production examples keep `PAYMENT_PROVIDER_ENABLED=stripe`, so `/payments/provider-webhooks/fake` is not exposed.

`STRIPE_API_VERSION` is optional. When set, the application applies it as a Stripe request-level API-version override for PaymentIntent creation, refund creation, and provider-state reads. When unset, Stripe Java SDK/account defaults apply.

To try Stripe's sandbox locally, see the [demo walkthrough](demo.md#optional-stripe-sandbox-run).

## Payment And Refund Semantics

Payment creation and refund endpoints require an `Idempotency-Key` header. The key is scoped by customer, endpoint, and operation. The request body is hashed and stored with the first result.

- Same key plus same body returns the original stable response. If the provider has not confirmed the outcome it returns `503`, then the real outcome once it is known.
- Same key plus different body returns `409 Conflict`.
- Concurrent in-progress duplicates are rejected with a consistent conflict response.
- Database uniqueness or optimistic race conflicts return a sanitized `409 Conflict` Problem Details response.
- Transient database lock, deadlock, or query-timeout failures return a sanitized `503 Service Unavailable` Problem Details response and should be retried by the client.
- Successful payments post balanced ledger entries.
- Successful refunds post reversing ledger entries.
- Successful provider outcomes are persisted before ledger and audit side effects as `PROVIDER_SUCCEEDED_LEDGER_PENDING`.
- If ledger posting or audit recording fails after provider success, recovery retries local completion without calling the provider again.
- Only a clear rejection by the provider counts as a failure. After a timeout, a server error, or an unreadable answer the outcome is unknown, and no second charge is allowed until a webhook or reconciliation finds out what happened. If the provider has no record of the attempt after 15 minutes, it is failed and the order can be paid again.
- Ledger records are append-only; corrections use reversal transactions.
- A refund that definitely failed can be retried with a new `Idempotency-Key`; reusing the old key replays the failure. While another refund for the payment is pending, has an unknown outcome, or succeeded, a new refund returns `409 Conflict`. The database allows any number of failed refunds per payment but only one that has not failed.

Race-safety cases covered by tests:

- Concurrent payment attempts for one order result in one provider call.
- Concurrent payment attempts with different providers for one order result in one provider call.
- Stripe timeout does not allow a second attempt until reconciliation resolves the outcome.
- Stripe async pending results do not post ledger entries until success.
- Durable provider success is recovered locally after ledger/audit interruption without another provider side-effect call.
- Stripe webhook duplicate, concurrent, and out-of-order delivery does not duplicate ledger entries or corrupt order state.
- Stripe refund duplicate, concurrent, timeout, and webhook replay cases do not duplicate provider refunds or reversing ledger entries.
- Concurrent retries after a declined refund refund the payment once.
- Stuck Stripe `IN_PROGRESS` idempotency records are recovered to a stable response or flagged for manual review without a new provider side-effect call.

## Audit And Reconciliation

Sensitive workflows write audit events with actor, action, resource, internal request id, validated external correlation id, IP address, user agent, timestamp, previous hash, event hash, and HMAC-SHA256 signature over the event hash. Audit writes intentionally serialize on one singleton chain-state row so the project keeps one tamper-evident linear hash chain; sharded audit chains would be a separate architecture decision. The audit verification endpoint recalculates the hash chain, validates signatures when present, and reports the first broken event if tampering is detected. Verification can still take time on very large chains, but it does not load every audit event into one in-memory list.

The reconciliation report checks:

- Ledger transactions balance.
- Successful payments have capture ledger transactions.
- Successful refunds have reversing ledger transactions.
- Payments and refunds with an unknown outcome are looked up at the provider and completed or failed; any that are still unknown are flagged.
- Provider-success rows still stuck in `PROVIDER_SUCCEEDED_LEDGER_PENDING` after the recovery pass are flagged for operator review.
- Orphaned payments, refunds, or ledger transactions are flagged.

Reconciliation runs are materialized. `POST /reconciliation/runs` starts a bounded run for local/demo use, paging through records with `RECONCILIATION_BATCH_SIZE` and storing at most the first `RECONCILIATION_MAX_ISSUES_PER_RUN` issue rows while preserving the full issue count. `GET /reconciliation/report` reads the latest completed run and does not run reconciliation synchronously. API and scheduled reconciliation share one PostgreSQL advisory lock, so only one run can execute across application nodes. A concurrent API-triggered run returns `409 Conflict` with the active run id when available; a scheduled trigger skips if another run owns the lock. PostgreSQL releases the advisory lock when the holder connection closes, so a crashed node does not permanently block future runs. Any historical `RUNNING` row left by a crash is operational evidence for investigation, but the advisory lock is the source of truth for admission control.

## Authorization

Authentication uses standard Spring Security OAuth2 Resource Server JWT validation. Local development uses Keycloak from Docker Compose with a preloaded `ecommerce` realm. Tokens must be issued by the configured issuer, include the configured API audience, and come from an allowed authorized party such as the local `ecommerce-web` client. Production startup requires `OAUTH2_ALLOWED_AUTHORIZED_PARTIES` so JWT `azp` validation cannot be silently disabled.

Important authorities:

- `ROLE_CUSTOMER` plus scopes such as `cart:write`, `checkout:write`, `payment:create`, and `payment:refund`, and `order:read` or `payment:read` to look up the customer's own orders and payments.
- `ROLE_ADMIN` plus `product:write` for product management.
- `ROLE_AUDITOR` or `ROLE_ADMIN` plus `audit:read` for audit and reconciliation.
- `ROLE_AUDITOR` or `ROLE_ADMIN` plus `ledger:read` for ledger reads.
- `ROLE_OPS` for operational Actuator endpoints such as info, metrics, and Prometheus.

Realm roles remain accepted intentionally so the local Keycloak realm can express user roles once at the realm level. Client roles are trusted only from the configured API resource client, `ecommerce-api` by default; roles under any other `resource_access` client are ignored.

Ownership checks use the durable OAuth2 subject, not username or email claims. Customer profiles are created or returned by signing in through Keycloak and calling `POST /customer/profile/me`; the API does not accept anonymous password registration. Admin and auditor profile review uses `GET /admin/customer-profiles?page=0&size=50`; `size` is capped at 100 and the response includes `items`, `page`, `size`, `totalElements`, and `totalPages`.

## Abuse Protection And Request Handling

The API includes configurable abuse protection for sensitive endpoints:

- `POST /payments`
- `POST /payments/{paymentId}/refunds`
- `POST /payments/provider-webhooks/fake`
- `POST /payments/provider-webhooks/stripe`
- `POST /customer/profile/me`
- `GET /customer/profile/me`

Repeated requests from the same client identity receive a `429 Too Many Requests` Problem Details response with a `Retry-After` header when the application performs counting. The limiter uses trusted-proxy-aware request metadata, so `X-Forwarded-For` only affects identity when the immediate remote address is in `TRUSTED_PROXY_CIDRS`. `RATE_LIMIT_BACKEND` supports `in-memory`, `gateway`, and `redis`. Local and test default to `in-memory`; production requires `RATE_LIMIT_BACKEND=gateway` or `RATE_LIMIT_BACKEND=redis`, and startup rejects a blank or `in-memory` backend in prod.

The in-memory backend is for local/test only. It evicts inactive keys after the rate-limit window and rejects new limiter keys once `RATE_LIMIT_MAX_KEYS` is reached, keeping local memory bounded. The `gateway` backend delegates request counting to an external gateway/WAF and skips application-level counting. The `redis` backend uses shared Redis counters with TTL for multi-instance application enforcement. Provider webhook endpoints reject oversized bodies before controller logic using `WEBHOOK_MAX_BODY_BYTES`, even when `Content-Length` is missing or false. Normal JSON write APIs reject oversized bodies using `REQUEST_MAX_JSON_BODY_BYTES`; this covers payment, refund, checkout, cart item, and admin product writes. Body-size checks remain active for every backend. Production ingress or reverse proxy body-size limits are still required and should be set to the same or a lower value than the application limit for each route class.

For production multi-instance deployments, set `RATE_LIMIT_BACKEND=redis` and configure Spring Redis connection settings such as `SPRING_DATA_REDIS_HOST`/`SPRING_DATA_REDIS_PORT` or `SPRING_DATA_REDIS_URL`, or set `RATE_LIMIT_BACKEND=gateway` and enforce route limits in the gateway/WAF with trusted proxy configuration. Keep durable payment/refund idempotency records in PostgreSQL; do not move money-movement idempotency to Redis.

Every HTTP request receives an internally generated `X-Request-Id`; caller-provided `X-Request-Id` values are validated and stored only as `externalCorrelationId` for correlation. `X-Forwarded-For` is ignored unless the immediate remote address matches a CIDR in `TRUSTED_PROXY_CIDRS`; production deployments behind a reverse proxy must configure that list or rely on a platform layer that overwrites forwarding headers.

OpenAPI and Swagger UI are public in local/test by default for development. Production disables SpringDoc by default with `SPRINGDOC_API_DOCS_ENABLED=false` and `SPRINGDOC_SWAGGER_UI_ENABLED=false`. To expose authenticated production docs, set both SpringDoc flags to `true` and keep `OPENAPI_PUBLIC_DOCS_ENABLED=false`; only admin or auditor users can access docs. Setting `OPENAPI_PUBLIC_DOCS_ENABLED=true` intentionally makes docs public.

Actuator health, liveness, and readiness probes are anonymous so orchestration can check the service. Operational Actuator endpoints including `/actuator/info`, `/actuator/metrics/**`, and `/actuator/prometheus` require `ROLE_OPS`; customer, admin, and auditor tokens are not sufficient unless they also carry the ops role.

## Stock Event Stream

Product viewers can subscribe to advisory stock updates with Server-Sent Events:

```http
GET /products/{productId}/stock/stream
Accept: text/event-stream
Authorization: Bearer <access-token>
```

Stock events are written through the transactional outbox and then published to the in-memory SSE broadcaster. The processor claims due rows in one transaction, commits that claim, publishes outside the database transaction, and then marks the outbox row processed or failed in a second transaction. Abandoned `PROCESSING` rows time out and retry. SSE streams default to a five-minute timeout and are capped by `STOCK_STREAM_MAX_CONNECTIONS_PER_CLIENT` per product and authenticated subject, falling back to trusted client IP when no subject is available. Delivery is at least once, so any future non-advisory publisher must use the outbox event id as an idempotency key for external side effects.

The stream is intentionally advisory. Checkout still revalidates and reserves stock atomically in PostgreSQL. For multiple API instances, keep the outbox table and replace in-memory fan-out with Redis Pub/Sub, Kafka, or another shared event backbone.

## Production Container

Build the API image from a clean checkout:

```powershell
docker build -t ecommerce-api:local .
```

Run the container with production configuration injected through environment variables or a secret manager. Do not bake secrets into the image or commit real `.env` files. Production deployment starts from the Docker image and explicit environment variables; it does not use `compose.yaml`, the local Keycloak `start-dev` service, or the demo database and admin passwords.

```powershell
docker run --rm -p 8080:8080 `
    -e SPRING_PROFILES_ACTIVE=prod `
    -e ECOMMERCE_DB_URL="jdbc:postgresql://db.example.internal:5432/ecommerce" `
    -e ECOMMERCE_DB_USERNAME="ecommerce_app" `
    -e ECOMMERCE_DB_PASSWORD="<from-secret-manager>" `
    -e OAUTH2_ISSUER_URI="https://issuer.example.com/realms/ecommerce" `
    -e OAUTH2_REQUIRED_AUDIENCE="ecommerce-api" `
    -e OAUTH2_RESOURCE_CLIENT_ID="ecommerce-api" `
    -e OAUTH2_ALLOWED_AUTHORIZED_PARTIES="ecommerce-web" `
    -e PAYMENT_PROVIDER_ACTIVE="stripe" `
    -e PAYMENT_PROVIDER_ENABLED="stripe" `
    -e STRIPE_SECRET_KEY="<from-secret-manager>" `
    -e STRIPE_WEBHOOK_SECRET="<from-secret-manager>" `
    -e JAVA_OPTS="-XX:MaxRAMPercentage=75" `
    ecommerce-api:local
```

The image builds the Spring Boot jar with Maven and runs it as a non-root `ecommerce` user. It defaults to `SPRING_PROFILES_ACTIVE=prod`, `APP_ENVIRONMENT=prod`, and `APP_CONTAINERIZED=true`; overriding the container to use the `local` profile is intentionally rejected at startup. Flyway migrations run on application startup because `spring.flyway.enabled=true`, and the production profile uses `spring.jpa.hibernate.ddl-auto=validate`, so schema drift fails fast instead of mutating production tables.

Graceful shutdown is enabled with `server.shutdown=graceful`. Tune `SHUTDOWN_TIMEOUT` for the platform termination window so in-flight requests and lifecycle beans have time to drain.

## Supply Chain

The Maven wrapper verifies the Maven distribution with `distributionSha256Sum` in `.mvn/wrapper/maven-wrapper.properties`. GitHub Actions in `.github/workflows` are pinned to full commit SHAs with the source tag or branch kept as an inline comment, and Dependabot proposes weekly updates. CI workflow permissions are job-scoped: only jobs that upload SARIF receive `security-events: write`.

The Dockerfile and local Compose stack pin container images by digest instead of relying on mutable tags. The tag remains in each reference for readability, but Docker verifies the immutable `sha256` manifest digest. Refresh pinned digests only as an intentional maintenance change:

```powershell
docker buildx imagetools inspect eclipse-temurin:21-jdk-jammy
docker buildx imagetools inspect eclipse-temurin:21-jre-jammy
docker buildx imagetools inspect postgres:16-alpine
docker buildx imagetools inspect quay.io/keycloak/keycloak:26.6.4
```

Update `Dockerfile` and `compose.yaml` with the new manifest digests, then run `docker build -t ecommerce-api:local .` and `docker compose config`. Digest updates must go through the normal CI path so the Docker build, Trivy image scan, and other security gates evaluate the refreshed images before they are trusted.

To run the build and security checks locally (the `gitleaks` and `trivy` commands require those CLIs):

```powershell
.\mvnw.cmd -B -ntp verify
docker build -t ecommerce-api:local .
gitleaks detect --source . --redact
trivy image ecommerce-api:local
```

An OWASP Dependency-Check profile is also available with `.\mvnw.cmd -B -ntp -Pdependency-scan -DskipTests "-DnvdApiKey=$env:NVD_API_KEY" verify`. It requires an NVD API key and a bootstrapped vulnerability database.
