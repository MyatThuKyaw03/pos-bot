ALTER TABLE products ADD COLUMN IF NOT EXISTS variants JSONB DEFAULT '[]'::jsonb;

ALTER TABLE order_items ADD COLUMN IF NOT EXISTS variant_sku VARCHAR(100);
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS variant_attributes JSONB DEFAULT '{}'::jsonb;

