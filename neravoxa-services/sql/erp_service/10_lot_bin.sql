-- ─────────────────────────────────────────────────────────────────────
-- Lot/batch (dengan tanggal kedaluwarsa) dan lokasi rak gudang.
--
--  * lot_bin_settings   : aktif/tidak, tanggal mulai pencatatan, batas peringatan kedaluwarsa (hari).
--  * warehouse_bins     : rak/lokasi per gudang. Gudang yang punya rak aktif = gudang ber-rak (alokasi wajib menyebut rak).
--  * item_lot_settings  : item yang dilacak per lot (+ wajib tanggal kedaluwarsa, umur simpan default).
--  * inventory_lots     : nomor lot per item (tanggal produksi, kedaluwarsa).
--  * stock_allocations  : sub-ledger alokasi kuantitas ke (gudang, rak, lot). Sumber: gerakan stok (Movement — arah
--                         mengikuti jenis gerakan), saldo awal (Opening), atau pindah rak (BinTransfer). Alokasi milik
--                         gerakan yang dibatalkan otomatis tidak dihitung.
--  * bin_transfers      : pindah rak dalam satu gudang (tanpa gerakan stok; kuantitas gudang tidak berubah).
--
-- Gerakan bertanggal ≥ tanggal mulai untuk item ber-lot atau di gudang ber-rak perlu dialokasikan (penyimpanan untuk
-- barang masuk, pengambilan FEFO untuk barang keluar). Stok sebelum tanggal mulai dialokasikan lewat saldo awal.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–09.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS lot_bin_settings (
    id TEXT NOT NULL DEFAULT 'default',
    is_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    start_date DATE,
    expiry_warning_days INTEGER NOT NULL DEFAULT 30,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT lot_bin_settings_pkey PRIMARY KEY (id)
);

INSERT INTO lot_bin_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM lot_bin_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS warehouse_bins (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    warehouse_id TEXT NOT NULL,
    code TEXT NOT NULL,
    name TEXT,
    zone TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT warehouse_bins_pkey PRIMARY KEY (id),
    CONSTRAINT warehouse_bins_warehouse_code_key UNIQUE (warehouse_id, code)
);

CREATE TABLE IF NOT EXISTS item_lot_settings (
    item_id TEXT NOT NULL,
    track_lots BOOLEAN NOT NULL DEFAULT FALSE,
    track_expiry BOOLEAN NOT NULL DEFAULT FALSE,
    shelf_life_days INTEGER,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT item_lot_settings_pkey PRIMARY KEY (item_id)
);

CREATE TABLE IF NOT EXISTS inventory_lots (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    lot_number TEXT NOT NULL,
    mfg_date DATE,
    expiry_date DATE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT inventory_lots_pkey PRIMARY KEY (id),
    CONSTRAINT inventory_lots_item_lot_key UNIQUE (item_id, lot_number)
);

CREATE TABLE IF NOT EXISTS bin_transfers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    transfer_number TEXT NOT NULL,
    date TIMESTAMP(3) NOT NULL,
    item_id TEXT NOT NULL,
    warehouse_id TEXT NOT NULL,
    from_bin_id TEXT NOT NULL,
    to_bin_id TEXT NOT NULL,
    lot_id TEXT,
    quantity NUMERIC(15,3) NOT NULL,
    notes TEXT,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT bin_transfers_pkey PRIMARY KEY (id),
    CONSTRAINT bin_transfers_transfer_number_key UNIQUE (transfer_number)
);

CREATE TABLE IF NOT EXISTS stock_allocations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    -- source_type: Movement | Opening | BinTransfer
    source_type TEXT NOT NULL,
    stock_movement_id TEXT,
    bin_transfer_id TEXT,
    item_id TEXT NOT NULL,
    warehouse_id TEXT NOT NULL,
    bin_id TEXT,
    lot_id TEXT,
    -- direction: In | Out
    direction TEXT NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    date TIMESTAMP(3) NOT NULL,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT stock_allocations_pkey PRIMARY KEY (id),
    CONSTRAINT stock_allocations_quantity_positive CHECK (quantity > 0)
);

CREATE INDEX IF NOT EXISTS warehouse_bins_warehouse_id_idx ON warehouse_bins (warehouse_id);
CREATE INDEX IF NOT EXISTS inventory_lots_expiry_date_idx ON inventory_lots (expiry_date);
CREATE INDEX IF NOT EXISTS stock_allocations_item_warehouse_idx ON stock_allocations (item_id, warehouse_id);
CREATE INDEX IF NOT EXISTS stock_allocations_stock_movement_id_idx ON stock_allocations (stock_movement_id);
CREATE INDEX IF NOT EXISTS stock_allocations_lot_id_idx ON stock_allocations (lot_id);
CREATE INDEX IF NOT EXISTS stock_allocations_bin_id_idx ON stock_allocations (bin_id);
CREATE INDEX IF NOT EXISTS stock_allocations_bin_transfer_id_idx ON stock_allocations (bin_transfer_id);
CREATE INDEX IF NOT EXISTS stock_movements_item_warehouse_date_idx ON stock_movements (item_id, warehouse_id, date);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'warehouse_bins_warehouse_id_fkey') THEN
    ALTER TABLE warehouse_bins ADD CONSTRAINT warehouse_bins_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'item_lot_settings_item_id_fkey') THEN
    ALTER TABLE item_lot_settings ADD CONSTRAINT item_lot_settings_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'inventory_lots_item_id_fkey') THEN
    ALTER TABLE inventory_lots ADD CONSTRAINT inventory_lots_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_stock_movement_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_stock_movement_id_fkey FOREIGN KEY (stock_movement_id) REFERENCES stock_movements(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_bin_transfer_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_bin_transfer_id_fkey FOREIGN KEY (bin_transfer_id) REFERENCES bin_transfers(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_bin_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_bin_id_fkey FOREIGN KEY (bin_id) REFERENCES warehouse_bins(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_lot_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_lot_id_fkey FOREIGN KEY (lot_id) REFERENCES inventory_lots(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_item_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_allocations_warehouse_id_fkey') THEN
    ALTER TABLE stock_allocations ADD CONSTRAINT stock_allocations_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- ------------------------------------------------------------
-- Penjaga pembatalan gerakan stok: gerakan MASUK yang isinya (rak/lot) sudah diambil tidak boleh dibatalkan, karena
-- saldo rak/lot akan negatif. Berlaku untuk semua jalur pembatalan (STT, retur, opname, produksi, transfer, manual).
-- Diperiksa saat commit (DEFERRABLE INITIALLY DEFERRED) supaya pembatalan berpasangan dalam satu transaksi (mis. bahan
-- & hasil produksi) dinilai setelah semuanya diterapkan. ERRCODE P0LB1 dipetakan ke HTTP 400 dengan pesan ini.
-- ------------------------------------------------------------
-- Kuantitas untuk pesan error: tanpa nol di belakang, koma desimal (65 / 65,5 — bukan "65.000" yang terbaca enam puluh lima ribu).
CREATE OR REPLACE FUNCTION erp_qty_text(p NUMERIC) RETURNS TEXT AS $$
  SELECT replace(rtrim(rtrim(round(COALESCE(p, 0), 3)::text, '0'), '.'), '.', ',');
$$ LANGUAGE sql IMMUTABLE;

CREATE OR REPLACE FUNCTION lot_bin_check_movement_cancel() RETURNS trigger AS $$
DECLARE
  r RECORD;
  v_balance NUMERIC;
  v_place TEXT;
BEGIN
  FOR r IN
    SELECT DISTINCT a.item_id, a.warehouse_id, a.bin_id, a.lot_id
      FROM stock_allocations a
     WHERE a.stock_movement_id = NEW.id AND a.is_cancelled = FALSE AND a.direction = 'In'
  LOOP
    SELECT COALESCE(SUM(CASE WHEN x.direction = 'In' THEN x.quantity ELSE -x.quantity END), 0)
      INTO v_balance
      FROM stock_allocations x
      LEFT JOIN stock_movements xm ON xm.id = x.stock_movement_id
     WHERE x.item_id = r.item_id AND x.warehouse_id = r.warehouse_id
       AND x.bin_id IS NOT DISTINCT FROM r.bin_id AND x.lot_id IS NOT DISTINCT FROM r.lot_id
       AND x.is_cancelled = FALSE AND (x.stock_movement_id IS NULL OR xm.is_cancelled = FALSE);
    IF v_balance < -0.0005 THEN
      v_place := COALESCE('rak ' || (SELECT code FROM warehouse_bins WHERE id = r.bin_id), 'tanpa rak')
              || COALESCE(' / lot ' || (SELECT lot_number FROM inventory_lots WHERE id = r.lot_id), '');
      RAISE EXCEPTION 'Gerakan stok % tidak bisa dibatalkan: isi % sudah diambil atau dipindah (saldo akan menjadi %). Ubah dulu alokasi pengambilannya di menu Lot & Rak.',
        NEW.movement_number, v_place, erp_qty_text(v_balance)
        USING ERRCODE = 'P0LB1';
    END IF;
  END LOOP;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_lot_bin_movement_cancel ON stock_movements;
CREATE CONSTRAINT TRIGGER trg_lot_bin_movement_cancel
AFTER UPDATE OF is_cancelled ON stock_movements
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
WHEN (NEW.is_cancelled AND NOT OLD.is_cancelled)
EXECUTE FUNCTION lot_bin_check_movement_cancel();
