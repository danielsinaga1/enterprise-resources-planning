-- ─────────────────────────────────────────────────────────────────────
-- Hitung siklus (cycle count) berbasis kelas ABC.
--
--  * cycle_count_settings : batas kelas ABC (persen kumulatif nilai keluar), periode dasar (hari), frekuensi hitung per
--                           kelas (hari), dan toleransi akurasi (persen).
--  * item_cycle_classes   : kelas ABC manual per barang (menimpa hasil hitung otomatis).
--  * cycle_counts         : lembar hitung per gudang: Open → Submitted (membuat Stok Opname penyesuaian) | Cancelled.
--  * cycle_count_lines    : barang yang dihitung: stok sistem saat lembar dibuat (disembunyikan dari penghitung), hasil
--                           hitung, stok sistem saat submit, dan selisih.
--
-- Kelas otomatis: barang diurutkan menurut nilai keluar (Out/TransferOut × biaya) periode dasar; A = sampai batas A%
-- kumulatif, B = sampai batas B%, sisanya C (termasuk tanpa pergerakan).
-- Modul hak akses: Stok Opname (stock_opname).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–17.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS cycle_count_settings (
    id TEXT NOT NULL DEFAULT 'default',
    class_a_pct NUMERIC(5,2) NOT NULL DEFAULT 80,
    class_b_pct NUMERIC(5,2) NOT NULL DEFAULT 95,
    basis_days INTEGER NOT NULL DEFAULT 365,
    freq_a_days INTEGER NOT NULL DEFAULT 30,
    freq_b_days INTEGER NOT NULL DEFAULT 90,
    freq_c_days INTEGER NOT NULL DEFAULT 180,
    tolerance_pct NUMERIC(5,2) NOT NULL DEFAULT 2,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT cycle_count_settings_pkey PRIMARY KEY (id),
    CONSTRAINT cycle_count_settings_pct_check CHECK (class_a_pct > 0 AND class_a_pct < class_b_pct AND class_b_pct <= 100),
    CONSTRAINT cycle_count_settings_days_check CHECK (basis_days > 0 AND freq_a_days > 0 AND freq_b_days > 0 AND freq_c_days > 0),
    CONSTRAINT cycle_count_settings_tol_check CHECK (tolerance_pct >= 0 AND tolerance_pct <= 100)
);

INSERT INTO cycle_count_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM cycle_count_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS item_cycle_classes (
    item_id TEXT NOT NULL,
    abc_class CHAR(1) NOT NULL,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT item_cycle_classes_pkey PRIMARY KEY (item_id),
    CONSTRAINT item_cycle_classes_class_check CHECK (abc_class IN ('A', 'B', 'C'))
);

CREATE TABLE IF NOT EXISTS cycle_counts (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    count_number TEXT NOT NULL,
    date DATE NOT NULL,
    warehouse_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Open',
    notes TEXT,
    stock_opname_id TEXT,
    counted_by TEXT,
    created_by_id TEXT NOT NULL,
    submitted_by_id TEXT,
    submitted_at TIMESTAMP(3),
    cancel_reason TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT cycle_counts_pkey PRIMARY KEY (id),
    CONSTRAINT cycle_counts_number_key UNIQUE (count_number),
    CONSTRAINT cycle_counts_status_check CHECK (status IN ('Open', 'Submitted', 'Cancelled'))
);

CREATE TABLE IF NOT EXISTS cycle_count_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    cycle_count_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    item_id TEXT NOT NULL,
    abc_class CHAR(1) NOT NULL,
    snapshot_stock NUMERIC(15,3) NOT NULL,
    counted_qty NUMERIC(15,3),
    system_stock NUMERIC(15,3),
    difference NUMERIC(15,3),
    unit_cost NUMERIC(20,2),
    notes TEXT,
    CONSTRAINT cycle_count_lines_pkey PRIMARY KEY (id),
    CONSTRAINT cycle_count_lines_item_key UNIQUE (cycle_count_id, item_id),
    CONSTRAINT cycle_count_lines_qty_check CHECK (counted_qty IS NULL OR counted_qty >= 0)
);

CREATE INDEX IF NOT EXISTS cycle_counts_wh_status_idx ON cycle_counts (warehouse_id, status);
CREATE INDEX IF NOT EXISTS cycle_count_lines_item_idx ON cycle_count_lines (item_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'item_cycle_classes_item_fkey') THEN
    ALTER TABLE item_cycle_classes ADD CONSTRAINT item_cycle_classes_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'cycle_counts_wh_fkey') THEN
    ALTER TABLE cycle_counts ADD CONSTRAINT cycle_counts_wh_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'cycle_counts_opname_fkey') THEN
    ALTER TABLE cycle_counts ADD CONSTRAINT cycle_counts_opname_fkey FOREIGN KEY (stock_opname_id) REFERENCES stock_opnames(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'cycle_count_lines_count_fkey') THEN
    ALTER TABLE cycle_count_lines ADD CONSTRAINT cycle_count_lines_count_fkey FOREIGN KEY (cycle_count_id) REFERENCES cycle_counts(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'cycle_count_lines_item_fkey') THEN
    ALTER TABLE cycle_count_lines ADD CONSTRAINT cycle_count_lines_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
