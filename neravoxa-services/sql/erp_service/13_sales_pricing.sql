-- ─────────────────────────────────────────────────────────────────────
-- Harga jual & batas kredit pelanggan.
--
--  * price_lists          : daftar harga (kode, masa berlaku, aktif). Satu daftar boleh ditandai bawaan (is_default):
--                           dipakai pelanggan yang tidak punya daftar harga sendiri.
--  * price_list_items     : harga per barang / jasa, bertingkat menurut kuantitas minimum (min_qty), dengan diskon %.
--  * party_sales_terms    : syarat penjualan per pelanggan: batas kredit, penahanan kredit (+ alasan), daftar harga.
--  * sales_credit_settings: cara batas kredit diberlakukan — Off (tidak diperiksa), Warn (hanya peringatan), Block
--                           (Sales Order & Surat Jalan ditolak) — dan apakah pesanan terbuka ikut dihitung.
--
-- Pemakaian kredit = piutang (parties.outstanding_amount) + nilai Sales Order aktif yang belum ditagih.
-- Tanpa modul hak akses baru: halaman memakai modul Sales Order; batas kredit & penahanan butuh kapabilitas
-- sales.credit_manage.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–12.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS sales_credit_settings (
    id TEXT NOT NULL DEFAULT 'default',
    mode TEXT NOT NULL DEFAULT 'Off',
    include_open_orders BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_credit_settings_pkey PRIMARY KEY (id),
    CONSTRAINT sales_credit_settings_mode_check CHECK (mode IN ('Off', 'Warn', 'Block'))
);

INSERT INTO sales_credit_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM sales_credit_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS price_lists (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    valid_from DATE,
    valid_to DATE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT price_lists_pkey PRIMARY KEY (id),
    CONSTRAINT price_lists_code_key UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS price_list_items (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    price_list_id TEXT NOT NULL,
    inventory_item_id TEXT,
    service_item_id TEXT,
    min_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    price NUMERIC(15,2) NOT NULL,
    discount_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    CONSTRAINT price_list_items_pkey PRIMARY KEY (id),
    CONSTRAINT price_list_items_target_check CHECK ((inventory_item_id IS NOT NULL) <> (service_item_id IS NOT NULL)),
    CONSTRAINT price_list_items_price_check CHECK (price >= 0 AND min_qty >= 0 AND discount_pct >= 0 AND discount_pct <= 100)
);

CREATE TABLE IF NOT EXISTS party_sales_terms (
    party_id TEXT NOT NULL,
    credit_limit NUMERIC(15,2),
    is_on_hold BOOLEAN NOT NULL DEFAULT FALSE,
    hold_reason TEXT,
    price_list_id TEXT,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT party_sales_terms_pkey PRIMARY KEY (party_id),
    CONSTRAINT party_sales_terms_limit_check CHECK (credit_limit IS NULL OR credit_limit >= 0)
);

-- Hanya satu daftar harga bawaan.
CREATE UNIQUE INDEX IF NOT EXISTS price_lists_default_idx ON price_lists (is_default) WHERE is_default = TRUE;
-- Satu harga per barang/jasa × tingkat kuantitas dalam satu daftar.
CREATE UNIQUE INDEX IF NOT EXISTS price_list_items_item_tier_idx ON price_list_items (price_list_id, inventory_item_id, min_qty)
    WHERE inventory_item_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS price_list_items_service_tier_idx ON price_list_items (price_list_id, service_item_id, min_qty)
    WHERE service_item_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS price_list_items_inventory_idx ON price_list_items (inventory_item_id);
CREATE INDEX IF NOT EXISTS price_list_items_service_idx ON price_list_items (service_item_id);
CREATE INDEX IF NOT EXISTS party_sales_terms_price_list_idx ON party_sales_terms (price_list_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'price_list_items_price_list_id_fkey') THEN
    ALTER TABLE price_list_items ADD CONSTRAINT price_list_items_price_list_id_fkey FOREIGN KEY (price_list_id) REFERENCES price_lists(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'price_list_items_inventory_item_id_fkey') THEN
    ALTER TABLE price_list_items ADD CONSTRAINT price_list_items_inventory_item_id_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'price_list_items_service_item_id_fkey') THEN
    ALTER TABLE price_list_items ADD CONSTRAINT price_list_items_service_item_id_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_sales_terms_party_id_fkey') THEN
    ALTER TABLE party_sales_terms ADD CONSTRAINT party_sales_terms_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_sales_terms_price_list_id_fkey') THEN
    ALTER TABLE party_sales_terms ADD CONSTRAINT party_sales_terms_price_list_id_fkey FOREIGN KEY (price_list_id) REFERENCES price_lists(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;

-- Nilai Sales Order aktif milik pelanggan yang belum ditagih (porsi baris yang belum masuk invoice aktif, dikalikan
-- perbandingan grand total terhadap subtotal agar potongan, PPN, dan biaya lain ikut terhitung).
CREATE OR REPLACE FUNCTION sales_open_order_value(p_party TEXT) RETURNS NUMERIC AS $$
  SELECT COALESCE(SUM(CASE WHEN so.subtotal > 0 THEN so.grand_total * LEAST(1, GREATEST(0, x.open_amount / so.subtotal)) ELSE 0 END), 0)
  FROM sales_orders so
  CROSS JOIN LATERAL (
      SELECT COALESCE(SUM(soi.amount * GREATEST(0, 1 - COALESCE(inv.qty, 0) / NULLIF(soi.quantity, 0))), 0) AS open_amount
      FROM sales_order_items soi
      LEFT JOIN LATERAL (
          SELECT SUM(sii.quantity) AS qty
          FROM sales_invoice_items sii
          JOIN sales_invoices si ON si.id = sii.sales_invoice_id AND si.status <> 'Cancelled'
          LEFT JOIN delivery_order_items doi ON doi.id = sii.delivery_order_item_id
          WHERE sii.sales_order_item_id = soi.id OR doi.sales_order_item_id = soi.id
      ) inv ON TRUE
      WHERE soi.sales_order_id = so.id
  ) x
  WHERE so.party_id = p_party AND so.status IN ('Submitted', 'PartiallyDelivered', 'FullyDelivered');
$$ LANGUAGE sql STABLE;

-- Jejak persetujuan Sales Order yang melampaui batas kredit (diisi saat submit dengan pelampauan disetujui).
ALTER TABLE sales_orders ADD COLUMN IF NOT EXISTS credit_override_by_id TEXT;
ALTER TABLE sales_orders ADD COLUMN IF NOT EXISTS credit_override_at TIMESTAMP(3);
