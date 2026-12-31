-- ─────────────────────────────────────────────────────────────────────
-- Barcode gudang: barcode pabrik/kemasan per barang.
--
--  * item_barcodes : satu barang boleh punya beberapa barcode (EAN/UPC pabrik, barcode dus, kode pemasok). pack_qty =
--                    isi per pindai dalam satuan stok barang (mis. barcode dus isi 12 → 12).
--
-- Label cetakan ERP (barang, rak, lot, nomor seri, pick list, lembar hitung) berisi "NVX1:<jenis>:<id>" sehingga tidak
-- perlu tabel: id tidak berubah walau kode/nama diganti, dan kode rak/lot yang sama di gudang/barang lain tidak tertukar.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–31.
-- ─────────────────────────────────────────────────────────────────────

-- Kunci pembanding barcode. GTIN (8–14 digit) disamakan panjangnya karena pemindai berbeda mengirim UPC-A sebagai
-- 12 digit atau EAN-13 berawalan 0; selain itu tanpa membedakan huruf besar/kecil.
CREATE OR REPLACE FUNCTION erp_barcode_key(p TEXT) RETURNS TEXT AS $$
  SELECT CASE WHEN btrim(p) ~ '^[0-9]{8,14}$' THEN lpad(btrim(p), 14, '0') ELSE upper(btrim(p)) END;
$$ LANGUAGE sql IMMUTABLE;

CREATE TABLE IF NOT EXISTS item_barcodes (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    barcode TEXT NOT NULL,
    label TEXT,
    pack_qty NUMERIC(15,3) NOT NULL DEFAULT 1,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT item_barcodes_pkey PRIMARY KEY (id),
    CONSTRAINT item_barcodes_pack_qty_check CHECK (pack_qty > 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS item_barcodes_key_idx ON item_barcodes (erp_barcode_key(barcode));
CREATE INDEX IF NOT EXISTS item_barcodes_item_id_idx ON item_barcodes (item_id);

-- Pencarian kode hasil pindai (tanpa membedakan huruf besar/kecil).
CREATE INDEX IF NOT EXISTS inventory_items_code_upper_idx ON inventory_items (upper(code));
CREATE INDEX IF NOT EXISTS warehouse_bins_code_upper_idx ON warehouse_bins (upper(code));
CREATE INDEX IF NOT EXISTS inventory_lots_number_upper_idx ON inventory_lots (upper(lot_number));
CREATE INDEX IF NOT EXISTS serial_numbers_serial_upper_idx ON serial_numbers (upper(serial_no));

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'item_barcodes_item_id_fkey') THEN
    ALTER TABLE item_barcodes ADD CONSTRAINT item_barcodes_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
