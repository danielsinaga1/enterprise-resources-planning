-- ─────────────────────────────────────────────────────────────────────
-- Daftar Pemasok yang Disetujui (Approved Supplier List / ASL).
--
--  * supplier_approval_settings: cara pemeriksaan saat PO diajukan — Off, Warn (peringatan di respons), Block (ditolak).
--  * approved_suppliers        : pemasok per barang: Approved (disetujui), Conditional (disetujui bersyarat — selalu
--                                diberi peringatan), Blocked (diblokir — ditolak selama pemeriksaan aktif), dengan masa
--                                berlaku, kode barang di pemasok, dan lead time.
--
-- Barang tanpa satu pun baris ASL tidak dikendalikan (bebas pemasok). Barang yang punya baris ASL hanya boleh dibeli dari
-- pemasok Approved/Conditional yang berlaku pada tanggal PO.
-- Modul hak akses: memakai Pesanan Pembelian (purchase_order).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–14.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS supplier_approval_settings (
    id TEXT NOT NULL DEFAULT 'default',
    mode TEXT NOT NULL DEFAULT 'Off',
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT supplier_approval_settings_pkey PRIMARY KEY (id),
    CONSTRAINT supplier_approval_settings_mode_check CHECK (mode IN ('Off', 'Warn', 'Block'))
);

INSERT INTO supplier_approval_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM supplier_approval_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS approved_suppliers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Approved',
    valid_from DATE,
    valid_to DATE,
    supplier_item_code TEXT,
    lead_time_days INTEGER,
    notes TEXT,
    approved_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT approved_suppliers_pkey PRIMARY KEY (id),
    CONSTRAINT approved_suppliers_item_party_key UNIQUE (item_id, party_id),
    CONSTRAINT approved_suppliers_status_check CHECK (status IN ('Approved', 'Conditional', 'Blocked')),
    CONSTRAINT approved_suppliers_lead_check CHECK (lead_time_days IS NULL OR lead_time_days >= 0),
    CONSTRAINT approved_suppliers_validity_check CHECK (valid_from IS NULL OR valid_to IS NULL OR valid_to >= valid_from)
);

CREATE INDEX IF NOT EXISTS approved_suppliers_party_idx ON approved_suppliers (party_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approved_suppliers_item_id_fkey') THEN
    ALTER TABLE approved_suppliers ADD CONSTRAINT approved_suppliers_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approved_suppliers_party_id_fkey') THEN
    ALTER TABLE approved_suppliers ADD CONSTRAINT approved_suppliers_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
