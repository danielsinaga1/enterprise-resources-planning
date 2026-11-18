-- ─────────────────────────────────────────────────────────────────────
-- Nomor seri per unit barang (serial number tracking).
--
--  * item_serial_settings : barang yang dilacak per nomor seri, berlaku mulai tanggal berapa, masa garansi (bulan),
--                           dan awalan untuk membuat urutan nomor.
--  * serial_numbers       : katalog nomor seri; unik per barang.
--  * serial_events        : riwayat masuk/keluar satu nomor seri. Sumber: gerakan stok (Movement — arah mengikuti
--                           jenis gerakan) atau saldo awal (Opening). Event milik gerakan yang dibatalkan otomatis
--                           tidak dihitung.
--
-- Posisi nomor seri = gudang dengan saldo event aktif (Σ masuk − keluar) = 1; tanpa saldo berarti sudah keluar
-- (dikirim ke pelanggan, transfer, penyesuaian) atau belum pernah masuk. Gerakan bertanggal ≥ tanggal mulai untuk
-- barang bernomor seri perlu diberi nomor seri: masuk → daftarkan nomor, keluar → pilih nomor yang ada di gudang itu.
-- Stok sebelum tanggal mulai didaftarkan lewat saldo awal.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–19.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS item_serial_settings (
    item_id TEXT NOT NULL,
    track_serial BOOLEAN NOT NULL DEFAULT FALSE,
    tracked_since DATE,
    warranty_months INTEGER,
    serial_prefix TEXT,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT item_serial_settings_pkey PRIMARY KEY (item_id),
    CONSTRAINT item_serial_settings_warranty_check CHECK (warranty_months IS NULL OR warranty_months BETWEEN 0 AND 600)
);

CREATE TABLE IF NOT EXISTS serial_numbers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    serial_no TEXT NOT NULL,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT serial_numbers_pkey PRIMARY KEY (id),
    CONSTRAINT serial_numbers_item_serial_key UNIQUE (item_id, serial_no)
);

CREATE TABLE IF NOT EXISTS serial_events (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    serial_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    -- source_type: Movement | Opening
    source_type TEXT NOT NULL,
    stock_movement_id TEXT,
    warehouse_id TEXT NOT NULL,
    -- direction: In | Out
    direction TEXT NOT NULL,
    date TIMESTAMP(3) NOT NULL,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT serial_events_pkey PRIMARY KEY (id),
    CONSTRAINT serial_events_direction_check CHECK (direction IN ('In', 'Out')),
    CONSTRAINT serial_events_source_check CHECK (source_type IN ('Movement', 'Opening'))
);

CREATE INDEX IF NOT EXISTS serial_numbers_item_id_idx ON serial_numbers (item_id);
-- "sn-01" dan "SN-01" dianggap nomor yang sama.
CREATE UNIQUE INDEX IF NOT EXISTS serial_numbers_item_serial_upper_key ON serial_numbers (item_id, upper(serial_no));
CREATE INDEX IF NOT EXISTS serial_events_serial_id_idx ON serial_events (serial_id);
CREATE INDEX IF NOT EXISTS serial_events_stock_movement_id_idx ON serial_events (stock_movement_id);
CREATE INDEX IF NOT EXISTS serial_events_item_warehouse_idx ON serial_events (item_id, warehouse_id);
-- Satu nomor seri sekali per gerakan.
CREATE UNIQUE INDEX IF NOT EXISTS serial_events_movement_serial_key ON serial_events (stock_movement_id, serial_id)
    WHERE is_cancelled = FALSE AND stock_movement_id IS NOT NULL;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'item_serial_settings_item_id_fkey') THEN
    ALTER TABLE item_serial_settings ADD CONSTRAINT item_serial_settings_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'serial_numbers_item_id_fkey') THEN
    ALTER TABLE serial_numbers ADD CONSTRAINT serial_numbers_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'serial_events_serial_id_fkey') THEN
    ALTER TABLE serial_events ADD CONSTRAINT serial_events_serial_id_fkey FOREIGN KEY (serial_id) REFERENCES serial_numbers(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'serial_events_item_id_fkey') THEN
    ALTER TABLE serial_events ADD CONSTRAINT serial_events_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'serial_events_stock_movement_id_fkey') THEN
    ALTER TABLE serial_events ADD CONSTRAINT serial_events_stock_movement_id_fkey FOREIGN KEY (stock_movement_id) REFERENCES stock_movements(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'serial_events_warehouse_id_fkey') THEN
    ALTER TABLE serial_events ADD CONSTRAINT serial_events_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Event yang berlaku: tidak dibatalkan dan gerakan sumbernya (bila ada) tidak dibatalkan.
CREATE OR REPLACE VIEW serial_event_active AS
SELECT e.*
  FROM serial_events e
  LEFT JOIN stock_movements m ON m.id = e.stock_movement_id
 WHERE e.is_cancelled = FALSE AND (e.stock_movement_id IS NULL OR m.is_cancelled = FALSE);

-- Masalah posisi satu nomor seri: 'out' bila saldo suatu gudang negatif (keluar tanpa masuk), 'in' bila ada di dua
-- tempat sekaligus atau dua kali di satu gudang; NULL bila sehat.
CREATE OR REPLACE FUNCTION serial_position_problem(p_serial_id TEXT) RETURNS TEXT AS $$
  SELECT CASE WHEN min(x.b) < 0 THEN 'out' WHEN max(x.b) > 1 OR sum(GREATEST(x.b, 0)) > 1 THEN 'in' END
    FROM (SELECT SUM(CASE WHEN a.direction = 'In' THEN 1 ELSE -1 END) AS b
            FROM serial_event_active a
           WHERE a.serial_id = p_serial_id
           GROUP BY a.warehouse_id) x;
$$ LANGUAGE sql STABLE;

-- ------------------------------------------------------------
-- Penjaga pembatalan gerakan stok: nomor seri yang sudah dipakai gerakan lain sesudahnya membuat posisinya tidak
-- masuk akal bila gerakan ini dibatalkan (keluar tanpa pernah masuk, atau ada di dua gudang). Berlaku untuk semua jalur
-- pembatalan (STT, surat jalan, retur, opname, produksi, transfer, manual). DEFERRABLE INITIALLY DEFERRED supaya
-- pembatalan berpasangan dalam satu transaksi (mis. transfer keluar & masuk) dinilai setelah semuanya diterapkan.
-- ERRCODE P0SN1 dipetakan ke HTTP 400 dengan pesan ini.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION serial_check_movement_cancel() RETURNS trigger AS $$
DECLARE
  r RECORD;
  v_problem TEXT;
BEGIN
  FOR r IN
    SELECT DISTINCT e.serial_id, s.serial_no
      FROM serial_events e
      JOIN serial_numbers s ON s.id = e.serial_id
     WHERE e.stock_movement_id = NEW.id AND e.is_cancelled = FALSE
  LOOP
    v_problem := serial_position_problem(r.serial_id);
    IF v_problem = 'out' THEN
      RAISE EXCEPTION 'Gerakan stok % tidak bisa dibatalkan: nomor seri % sudah keluar lewat gerakan lain. Lepas dulu nomor seri itu dari gerakan keluarnya di menu Nomor Seri.',
        NEW.movement_number, r.serial_no
        USING ERRCODE = 'P0SN1';
    ELSIF v_problem = 'in' THEN
      RAISE EXCEPTION 'Gerakan stok % tidak bisa dibatalkan: nomor seri % sudah tercatat masuk lagi lewat gerakan lain. Lepas dulu nomor seri itu dari gerakan masuknya di menu Nomor Seri.',
        NEW.movement_number, r.serial_no
        USING ERRCODE = 'P0SN1';
    END IF;
  END LOOP;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_serial_movement_cancel ON stock_movements;
CREATE CONSTRAINT TRIGGER trg_serial_movement_cancel
AFTER UPDATE OF is_cancelled ON stock_movements
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
WHEN (NEW.is_cancelled AND NOT OLD.is_cancelled)
EXECUTE FUNCTION serial_check_movement_cancel();
