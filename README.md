# Multi-Tenant Seller POS & Conversational Order Bot

A multi-tenant Seller Point-of-Sale (POS) backend, web portal suite, and bilingual (Burmese & English) Telegram conversational ordering bot built with **Spring Boot**, **PostgreSQL 16**, **Redis 7**, and **Ollama / Gemini function calling**.

Designed with strict tenant isolation, zero-oversell inventory locking, hierarchical product variants, automatic 15-minute reservation expiry, and dynamic PNG order receipt generation.

---

## Key Features

- **Strict Multi-Tenant Architecture**
  - Every tenant-scoped table (`products`, `orders`, `order_items`) enforces `tenant_id UUID NOT NULL` referencing `merchants(id)`.
  - Dedicated Super-Admin Control Plane (`/admin-login.html` -> `/admin.html`) and isolated Merchant POS Terminal (`/merchant-login.html` -> `/pos.html`) backed by HTTP-only session cookies.
- **Zero-Oversell Inventory Engine**
  - Tracks `total_stock`, `reserved_stock`, and `available_stock = total_stock - reserved_stock`, protected by a PostgreSQL `CHECK (total_stock - reserved_stock >= 0)` constraint.
  - Uses JPA `@Version` optimistic locking on catalog updates and sorted-ID pessimistic locking (`SELECT ... FOR UPDATE`) during order reservations to prevent overselling and deadlocks.
  - Supports both **simple single-stock products** and **hierarchical leaf variants** (e.g. `Color` -> `Size`) with independent per-variant stock tracking in `JSONB`.
- **Order Lifecycle & 15-Minute Stock Hold**
  - `PENDING` (locks stock for 15 minutes) -> `CONFIRMED` (permanently deducts `total_stock` and clears `reserved_stock`) or `CANCELLED` / `EXPIRED` (releases `reserved_stock` back to available inventory).
  - Scheduled expiry worker (`OrderReservationExpiryScheduler`) automatically releases expired reservations every 60 seconds.
- **Bilingual Conversational Order Bot (Burmese & English)**
  - Handles Telegram webhooks at `POST /api/v1/webhooks/telegram/{tenantId}` with constant-time `X-Telegram-Bot-Api-Secret-Token` validation and `update_id` deduplication.
  - Integrates with local **Ollama** (via `Modelfile`, defaulting to `posbot-ai` / backup `qwen2.5:3b`) with function calling (`searchProductStock`, `stageOrderItems`, `checkOrderStatus`) plus a deterministic bilingual fallback planner.
  - Supports multi-turn hierarchical variant selection (e.g. Color -> Size & Qty), single-message multi-variant ordering, and a Redis-backed checkout flow (`AWAITING_NAME` -> `AWAITING_PHONE` -> `AWAITING_ADDRESS`).
- **Automated PNG Order Slips**
  - Headless Java `Graphics2D` receipt renderer (`OrderSlipImageService`) generates 800px PNG order slips with Myanmar Unicode font support, stores them under `APP_STORAGE_BASE_DIR`, streams them in the POS UI, and pushes them directly to buyers via Telegram `sendPhoto`.

---

## Tech Stack

| Layer | Technology |
| --- | --- |
| **Language & Framework** | Java 21, Spring Boot 3.4.3, Maven, Lombok |
| **Database & Migrations** | PostgreSQL 16, Spring Data JPA, Flyway (`V1`–`V5`) |
| **Cache & Session State** | Redis 7 (with in-memory fallback for chat/checkout/variant state) |
| **AI & Messaging** | Ollama (`/api/chat` with tool calling) / Gemini config, Telegram Bot API |
| **Web Portals** | Static HTML + Tailwind CSS (`/admin-login.html`, `/admin.html`, `/merchant-login.html`, `/pos.html`) |
| **Testing** | JUnit 5, Spring MockMvc, MockRestServiceServer, H2 (PostgreSQL mode) |

---

## Project Structure

```text
.
├── docker-compose.yml                 # Local PostgreSQL 16 & Redis 7 services
├── Modelfile                          # Custom Ollama model definition (posbot-ai)
├── pom.xml                            # Maven dependencies & build configuration
├── .env.example                       # Environment variable template
├── scripts/                           # Shell verification scripts (Phase 1A–1C)
└── src/
    ├── main/
    │   ├── java/com/brlrlr/posbot/
    │   │   ├── bot/                   # Telegram webhook, Ollama/Gemini gateway, tools, Redis chat sessions
    │   │   ├── common/                # ApiResponse wrapper & global exception handler
    │   │   ├── order/                 # Order state machine, atomic stock reservation, expiry job, PNG slips
    │   │   ├── pos/                   # Super-Admin, Merchant, Product, and Order POS controllers & services
    │   │   └── security/              # Portal authentication endpoints, sessions, route filter
    │   └── resources/
    │       ├── application.yml        # Application configuration (reads optional `.env`)
    │       ├── db/migration/          # Flyway SQL migrations (V1–V5)
    │       └── static/                # Admin & Merchant POS web portals
    └── test/
        ├── java/com/brlrlr/posbot/    # Integration tests (Catalog, Reservation, Slip PNG, Webhook)
        └── resources/
            └── application-test.yml   # H2 in-memory test profile
```

---

## Getting Started

### Prerequisites

- **Java 21+**
- **Maven 3.9+**
- **Docker & Docker Compose** (for PostgreSQL 16 and Redis 7)
- *(Optional)* **Ollama** installed locally if you want live LLM inference instead of the deterministic bilingual fallback

### 1. Configure Environment Variables

Copy `.env.example` to `.env` and fill in your own secrets and local settings:

```bash
cp .env.example .env
```

Key variables to update in `.env`:
- `POSTGRES_PASSWORD` — PostgreSQL password used by both Docker Compose and Spring Boot
- `ADMIN_MASTER_KEY` — Strong master key for Super-Admin login (`/admin-login.html`)
- `TELEGRAM_WEBHOOK_SECRET` — Random secret token verified against `X-Telegram-Bot-Api-Secret-Token`
- `OLLAMA_ENABLED` / `OLLAMA_MODEL` — Set `OLLAMA_ENABLED=false` to run purely with the built-in deterministic bilingual fallback planner

### 2. Start PostgreSQL & Redis

```bash
docker compose up -d
```

### 3. *(Optional)* Build the Local Ollama Model

If running with `OLLAMA_ENABLED=true`:

```bash
ollama pull gemma4:e4b
ollama create posbot-ai -f Modelfile
```

### 4. Run the Application

```bash
mvn spring-boot:run
```

Flyway will automatically apply all database migrations (`V1`–`V5`) on startup. The server runs on `http://localhost:8080`.

### 5. Access the Web Portals

1. **Super-Admin Console:** Open `http://localhost:8080/admin-login.html` and sign in with your `ADMIN_MASTER_KEY`.
   - Register a new merchant store (this generates a Merchant Tenant UUID) and bind its Telegram `@BotFather` token.
2. **Merchant POS Terminal:** Open `http://localhost:8080/merchant-login.html` and sign in with the Merchant Tenant UUID.
   - Add simple or variant-based products, monitor live `PENDING` orders, confirm/cancel reservations, and view PNG Order Slips.

### 6. *(Optional)* Connect a Live Telegram Webhook

Expose port `8080` over HTTPS (for example via Cloudflare Tunnel or ngrok), then register the webhook with Telegram using your merchant's `@BotFather` token and Tenant UUID:

```bash
curl -X POST "https://api.telegram.org/bot<YOUR_BOT_TOKEN>/setWebhook" \
  -H "Content-Type: application/json" \
  -d '{
    "url": "https://<YOUR_PUBLIC_HTTPS_DOMAIN>/api/v1/webhooks/telegram/<MERCHANT_TENANT_UUID>",
    "secret_token": "<YOUR_TELEGRAM_WEBHOOK_SECRET>"
  }'
```

---

## API Overview

| Area | Method & Endpoint | Description |
| --- | --- | --- |
| **Auth** | `POST /api/v1/auth/admin/login` | Super-Admin sign-in using `ADMIN_MASTER_KEY` |
| **Auth** | `POST /api/v1/auth/merchant/login` | Merchant POS sign-in using Tenant UUID |
| **Admin** | `GET / POST /api/v1/admin/merchants` | List or register tenants (requires admin session or `X-Admin-Master-Key`) |
| **Admin** | `PATCH /api/v1/admin/merchants/{tenantId}/status` | Activate or suspend a merchant subscription |
| **Admin** | `PATCH /api/v1/admin/merchants/{tenantId}/token` | Bind or rotate a merchant's Telegram bot token |
| **POS Catalog** | `GET / POST /api/v1/pos/products` | List or create products (requires `X-Tenant-Id` header or `tenantId` param) |
| **POS Catalog** | `PATCH / PUT /api/v1/pos/products/{productId}` | Update product details or adjust stock with `@Version` optimistic locking |
| **POS Orders** | `GET / POST /api/v1/pos/orders` | List orders (optional `?status=PENDING`) or create an atomic stock reservation |
| **POS Orders** | `POST /api/v1/pos/orders/{orderId}/confirm` | Confirm a `PENDING` order and permanently deduct stock |
| **POS Orders** | `POST /api/v1/pos/orders/{orderId}/cancel` | Cancel a `PENDING` order and release reserved stock |
| **POS Orders** | `GET /api/v1/pos/orders/{orderId}/slip-image` | Stream (or render on demand) the 800px Order Slip PNG |
| **Bot Webhook** | `POST /api/v1/webhooks/telegram/{tenantId}` | Receive Telegram updates and execute conversational/tool workflows |

---

## Running Tests

Integration tests use an embedded H2 database in PostgreSQL compatibility mode with Flyway enabled and do not require running PostgreSQL, Redis, Ollama, or Telegram externally:

```bash
mvn test
```

You can also run the end-to-end curl verification scripts against a running local instance:

```bash
./scripts/verify_phase1a.sh
./scripts/verify_phase1b.sh
./scripts/verify_phase1c.sh
```
