# Project: Multi-Tenant Seller POS & Conversational Order Bot (Phase 1 MVP)

## Tech Stack & Environment

- **Language & Framework:** Java 25, Spring Boot 4.1+, Maven, Lombok
- **Database & Migration:** PostgreSQL 16, Flyway (`src/main/resources/db/migration`), Spring Data JPA
- **Cache & Locking:** Redis 7 (for chat session state and TTL reservation expiration)
- **AI / Bot Layer:** Gemini API with Function Calling (Tools) + Telegram Bot Webhook API

## Core Architectural Invariants (STRICT)

1. **Multi-Tenancy:** Every table (`merchants`, `products`, `orders`, `order_items`) MUST include `tenant_id UUID NOT NULL`.
2. **Zero-Oversell Stock Formula:**
   - `products` tracks `total_stock INT`, `reserved_stock INT`, and a generated or transactionally enforced `available_stock = total_stock - reserved_stock`.
   - Never allow `available_stock` to drop below 0. Use `@Version` optimistic locking or `SELECT ... FOR UPDATE` when reserving stock.
3. **Order Lifecycle States:**
   - `DRAFT` -> `PENDING` (locks stock for 15 mins) -> `CONFIRMED` (permanently deducts `total_stock` and clears `reserved_stock`) -> `CANCELLED` or `EXPIRED` (releases `reserved_stock` back to available pool).
4. **Clean Package Structure:**
   - `com.brlrlr.posbot.pos` (Seller POS Controllers, DTOs, Catalog/Stock Setup Services)
   - `com.brlrlr.posbot.order` (Order State Machine, Stock Reservation, Expiry Scheduler)
   - `com.brlrlr.posbot.bot` (Telegram Webhook, Gemini Function-Calling Tool Definitions)
   - `com.brlrlr.posbot.common` (Global Exception Handler, ApiResponse wrapper, Security)
