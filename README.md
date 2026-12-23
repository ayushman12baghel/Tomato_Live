# Tomato Live

Backend service for hyperlocal order dispatch and real-time rider tracking, built with **Java 21**, **Spring Boot 3.5**, **PostgreSQL 16**, and **Redis 7**.

## Status
- **Implemented:** Project scaffold, Flyway schema (`V1__init.sql`), JWT auth & 4 roles, unified `ApiError` format, `/docs`, `/health`, flag-gated `POST /api/eval/actors`, orders with scoped `Idempotency-Key`, role-checked state machine, raw-body HMAC-SHA256 payment webhook, Redis-only rider location ingestion (60s heartbeat), event-driven async dispatch worker (pending-slot reservation, expanding radius, 30s timeout rotation, DB reconciler), `GET /api/riders/:id/offers`, atomic 3-`UPDATE` offer acceptance, SSE live tracking with Haversine ETA, and grounded AI support (`POST /api/support/ask`) with deterministic ops delay classification.
- **Upcoming:** Real Postgres/Redis concurrency race tests, 300-order / 100-rider simulator script, optional bonuses, and cloud deployment.

## Prerequisites
- Java 21+ (Maven wrapper `./mvnw` / `mvnw.cmd` is included)
- Docker Desktop (for local PostgreSQL 16 and Redis 7)

## Quick Start (Local)

1. Copy `.env.example` to `.env` (or export the variables in your shell):
   ```powershell
   Copy-Item .env.example .env
   ```
2. Start PostgreSQL and Redis:
   ```powershell
   docker compose up -d
   ```
3. Run the backend with eval hooks enabled:
   ```powershell
   $env:ENABLE_EVAL_HOOKS = "true"
   .\mvnw.cmd spring-boot:run
   ```
4. Verify:
   - Liveness: `GET http://localhost:8080/health`
   - Readiness (Postgres + Redis): `GET http://localhost:8080/health/ready`
   - OpenAPI / Swagger UI: `http://localhost:8080/docs`

## Seed Eval Actors (when `ENABLE_EVAL_HOOKS=true`)

```powershell
curl.exe -X POST http://localhost:8080/api/eval/actors `
  -H "Content-Type: application/json" `
  -d '{\"riders\":2,\"restaurants\":1,\"customers\":1,\"near\":{\"lat\":12.9716,\"lng\":77.5946},\"rider_capacity\":2}'
```

Then inspect any returned JWT via `GET /api/auth/me` with `Authorization: Bearer <token>`.

## Environment Variables

| Variable | Default | Notes |
|---|---|---|
| `PORT` | `8080` | HTTP server port |
| `DB_URL` | `jdbc:postgresql://localhost:5432/tomato` | JDBC URL (use Neon in production) |
| `DB_USERNAME` | `tomato` | Postgres username |
| `DB_PASSWORD` | `tomato_local_pass` | Postgres password |
| `REDIS_URL` | `redis://localhost:6379` | Supports `redis://` and `rediss://` |
| `JWT_SECRET` | dev fallback (≥32 bytes) | Override with a random 32+ byte secret in prod |
| `JWT_EXPIRY_HOURS` | `168` | JWT lifetime |
| `PAYMENT_WEBHOOK_SECRET` | empty | Set to provider secret in prod |
| `ENABLE_EVAL_HOOKS` | `false` | Must be `true` to enable `POST /api/eval/actors` |
