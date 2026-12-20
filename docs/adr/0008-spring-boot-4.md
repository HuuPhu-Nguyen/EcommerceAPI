# ADR 0008: Spring Boot 4

## Status

Accepted. Supersedes the Spring Boot part of [ADR 0002](0002-java-21-spring-boot-3.md); Java 21 stays.

## Context

Open-source support for Spring Boot 3.5 ended in June 2026. In August 2026, two critical advisories were published for Spring Framework 6.2 (CVE-2026-47884 and CVE-2026-47890), and no public 6.2 release fixes them. The CI image scan fails on critical and high findings, so the build could not go green again on Spring Boot 3.5.

## Decision

Move to Spring Boot 4.2, which brings Spring Framework 7.1, Spring Security 7.2, Hibernate 7.4, Jackson 3, Tomcat 11 and Testcontainers 2.

Keep the API's behaviour unchanged across the upgrade:

- `spring.jackson.use-jackson2-defaults=true` keeps Jackson 2's defaults. Without it, Jackson 3 reorders JSON fields alphabetically and rejects a null or missing value for a primitive field such as a cart item's `quantity`. Those requests then fail with a 500 instead of a 400 validation error.
- `GlobalExceptionHandler` sets the problem detail's `instance` to the request path. Spring Framework 6 did this automatically, and 7 no longer does.

## Consequences

- The image scan passes again, and the project is back on a supported Spring Boot line, with open-source support until December 2027.
- Flyway now runs through `spring-boot-starter-flyway`. In Spring Boot 4, `flyway-core` on its own no longer triggers migrations on startup.
- Spring Security 7 publishes protected resource metadata at `/.well-known/oauth-protected-resource` and links to it from `WWW-Authenticate` on 401 responses (RFC 9728). Both are additive; the metadata names only the API's own URL.
- Actuator responses use their own JSON mapper, so health and metrics JSON now list fields alphabetically. Status codes and values are unchanged.
- Prometheus no longer exports the in-flight `*_active_seconds` timers, which Spring Boot 4 turns off by default. Set `management.metrics.observations.include-active-long-task-timer=true` to bring them back.
- Tests now use the Spring Boot 4 test starters, Jackson 3 (`tools.jackson`) and Testcontainers 2's `org.testcontainers.postgresql.PostgreSQLContainer`.

## Alternatives Considered

- Stay on Spring Boot 3.5 and suppress the two advisories in the scan: rejected. Spring Framework 6.2 gets no further public fixes, so the list would only grow.
- Spring Boot 4.0 or 4.1: rejected in favour of 4.2, which has the longest support window. Open-source support for 4.0 ends in December 2026.
