# ADR 0002: Java 21 And Spring Boot 3

## Status

Accepted. The Spring Boot part is superseded by [ADR 0008](0008-spring-boot-4.md); Java 21 still applies.

## Context

The current project targets a newer Java version than many enterprise teams would standardize on. It should match the platform versions bank engineering teams typically run and be easy to build locally.

## Decision

Use Java 21 LTS and Spring Boot 3.x.

Java 21 provides a long-term-support baseline with modern language/runtime features. Spring Boot 3.x provides the current Jakarta-based Spring ecosystem, including Spring Security, Spring Data JPA, validation, observability, and testing support.

## Consequences

- The project aligns with common enterprise upgrade paths.
- CI and local development can use a stable LTS JDK.
- Dependency choices should remain compatible with Spring Boot 3.x.
- The build should fail fast if run on an unsupported Java version.

## Alternatives Considered

- Java 24/25: rejected as the baseline because it is less conservative for bank-style enterprise environments.
- Older Java LTS versions: rejected because Java 21 is a stronger modern baseline while still being enterprise-realistic.
