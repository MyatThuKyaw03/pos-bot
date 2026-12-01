#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

echo "=== 1. Creating Merchant (MMK) ==="
MERCHANT_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/merchants" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Shwe Rangoon Mart",
    "telegramBotToken": "999888:TEST-BOT-TOKEN",
    "currency": "MMK"
  }')
echo "${MERCHANT_RESP}"
TENANT_ID=$(echo "${MERCHANT_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

echo ""
echo "=== 2. Creating Product TEA-101 (stock=30, price=8500 MMK) ==="
curl -sS -X POST "${BASE_URL}/api/v1/pos/products" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "sku": "TEA-101",
    "name": "Royal Myanmar Teamix",
    "price": 8500.00,
    "initialStock": 30
  }'
echo ""

echo ""
echo "=== 3. Buyer asks for TEA-101 stock in Burmese via Telegram Webhook ==="
curl -sS -X POST "${BASE_URL}/api/v1/webhooks/telegram/${TENANT_ID}" \
  -H "Content-Type: application/json" \
  -d '{
    "update_id": 1001,
    "message": {
      "message_id": 1,
      "chat": { "id": 888999, "type": "private" },
      "from": { "id": 888999, "first_name": "Ko", "last_name": "Min" },
      "text": "TEA-101 လက်ကျန် ဈေး ရှိလား"
    }
  }'
echo ""

echo ""
echo "=== 4. Buyer places an order (3x TEA-101) via Telegram Webhook ==="
ORDER_WEBHOOK_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/webhooks/telegram/${TENANT_ID}" \
  -H "Content-Type: application/json" \
  -d '{
    "update_id": 1002,
    "message": {
      "message_id": 2,
      "chat": { "id": 888999, "type": "private" },
      "from": { "id": 888999, "first_name": "Ko", "last_name": "Min" },
      "text": "TEA-101 3 ခု မှာမယ်"
    }
  }')
echo "${ORDER_WEBHOOK_RESP}"
ORDER_NUM=$(echo "${ORDER_WEBHOOK_RESP}" | grep -oE 'ORD-[0-9]{8}-[0-9]{6}' | head -n1)

echo ""
echo "=== 5. Buyer checks Order Status (${ORDER_NUM}) via Telegram Webhook ==="
curl -sS -X POST "${BASE_URL}/api/v1/webhooks/telegram/${TENANT_ID}" \
  -H "Content-Type: application/json" \
  -d "{
    \"chatId\": \"888999\",
    \"customerName\": \"Ko Min\",
    \"text\": \"Check status for ${ORDER_NUM}\"
  }"
echo ""

