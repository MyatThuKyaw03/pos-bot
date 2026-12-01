#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"

echo "=== 1. Creating Merchant (MMK) ==="
MERCHANT_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/merchants" \
  -H "Content-Type: application/json" \
  -d '{
    "name": "Yangon Tea & Snacks Store",
    "telegramBotToken": "123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11",
    "currency": "MMK"
  }')

echo "${MERCHANT_RESP}"

TENANT_ID=$(echo "${MERCHANT_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)
echo "Resolved Tenant ID: ${TENANT_ID}"

echo ""
echo "=== 2. Creating Product 1 (TEA-001) ==="
P1_RESP=$(curl -sS -X POST "${BASE_URL}/api/v1/pos/products" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "sku": "TEA-001",
    "name": "Myanmar Royal Teamix (30 Packs)",
    "price": 8500.00,
    "initialStock": 50
  }')
echo "${P1_RESP}"
P1_ID=$(echo "${P1_RESP}" | grep -oE '"id":"[0-9a-fA-F-]{36}"' | head -n1 | cut -d'"' -f4)

echo ""
echo "=== 3. Creating Product 2 (SNK-002) ==="
curl -sS -X POST "${BASE_URL}/api/v1/pos/products" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "sku": "SNK-002",
    "name": "Lahpet Thoke Gift Box",
    "price": 12000.00,
    "initialStock": 30
  }'
echo ""

echo ""
echo "=== 4. Creating Product 3 (COF-003) ==="
curl -sS -X POST "${BASE_URL}/api/v1/pos/products" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "sku": "COF-003",
    "name": "Pyin Oo Lwin Arabica Coffee 250g",
    "price": 15500.00,
    "initialStock": 25
  }'
echo ""

echo ""
echo "=== 5. Updating Product 1 Price & Adding Stock (+15) with Optimistic Lock ==="
curl -sS -X PATCH "${BASE_URL}/api/v1/pos/products/${P1_ID}" \
  -H "Content-Type: application/json" \
  -H "X-Tenant-Id: ${TENANT_ID}" \
  -d '{
    "price": 9000.00,
    "stockDelta": 15,
    "version": 0
  }'
echo ""

echo ""
echo "=== 6. Listing All Products for Tenant ${TENANT_ID} ==="
curl -sS -X GET "${BASE_URL}/api/v1/pos/products" \
  -H "X-Tenant-Id: ${TENANT_ID}"
echo ""

