#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

echo "=== 1. Creating Merchant (MMK) ==="
MERCHANT_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/merchants" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Mandalay Coffee Roasters",
    "currency": "MMK"
  }')
echo "${MERCHANT_RESP}"
TENANT_ID=$(echo "${MERCHANT_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

echo ""
echo "=== 2. Creating Product DRIP-001 (stock=20, price=10000 MMK) ==="
P1_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/products" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "sku": "DRIP-001",
    "name": "Drip Coffee Box (10 Sachets)",
    "price": 10000.00,
    "initialStock": 20
  }')
echo "${P1_RESP}"
P1_ID=$(echo "${P1_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

echo ""
echo "=== 3. Creating Reservation Order #1 (qty=5) ==="
O1_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/orders" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d "{
    \"customerChatId\": \"99887766\",
    \"customerName\": \"Aung Aung\",
    \"items\": [
      { \"productId\": \"${P1_ID}\", \"quantity\": 5 }
    ]
  }")
echo "${O1_RESP}"
O1_ID=$(echo "${O1_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

echo ""
echo "=== 4. Listing PENDING Orders ==="
curl -sS -X GET "${BASE_URL}/api/v1/pos/orders?status=PENDING" \
  -H "X-Tenant-Id: ${TENANT_ID}"
echo ""

echo ""
echo "=== 5. Confirming Order #1 from POS ==="
curl -sS -X POST "${BASE_URL}/api/v1/pos/orders/${O1_ID}/confirm" \
  -H "X-Tenant-Id: ${TENANT_ID}"
echo ""

echo ""
echo "=== 6. Creating Reservation Order #2 (qty=3) and Cancelling from POS ==="
O2_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/orders" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d "{
    \"customerChatId\": \"55667788\",
    \"customerName\": \"Kyaw Kyaw\",
    \"items\": [
      { \"productId\": \"${P1_ID}\", \"quantity\": 3 }
    ]
  }")
O2_ID=$(echo "${O2_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

curl -sS -X POST "${BASE_URL}/api/v1/pos/orders/${O2_ID}/cancel" \
  -H "X-Tenant-Id: ${TENANT_ID}"
echo ""

echo ""
echo "=== 7. Checking Final Product Stock (Expected: total=15, reserved=0, available=15) ==="
curl -sS -X GET "${BASE_URL}/api/v1/pos/products/${P1_ID}" \
  -H "X-Tenant-Id: ${TENANT_ID}"
echo ""

