-- ─────────────────────────────────────────────────────────────────────
-- Routing, pusat kerja, dan kapasitas produksi.
--
--  * work_centers                : pusat kerja (mesin, lini, regu): jam kerja per hari, jumlah unit paralel, efisiensi %,
--                                  hari kerja (Senin..Minggu), tarif per jam (biaya konversi), pusat biaya opsional.
--  * work_center_downtime        : pengecualian kalender per tanggal (libur, perawatan): jam tersedia pada tanggal itu
--                                  (0 = tutup). work_center_id NULL = berlaku untuk semua pusat kerja.
--  * bom_operations              : routing per BOM: nomor operasi, pusat kerja, waktu setup (menit per SPK) dan waktu
--                                  proses (menit per unit hasil).
--  * production_order_operations : operasi SPK, disalin dari routing BOM saat SPK dibuat/diubah ketika Draft; rencana jam
--                                  dan jadwal (penjadwalan maju dari rencana mulai SPK, kapasitas tak terbatas).
--  * operation_reports           : laporan pengerjaan operasi (jam, hasil baik, reject). Realisasi operasi = Σ laporan aktif.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–20.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS work_centers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    hours_per_day NUMERIC(5,2) NOT NULL DEFAULT 8,
    units INTEGER NOT NULL DEFAULT 1,
    efficiency_pct NUMERIC(5,2) NOT NULL DEFAULT 100,
    -- Senin..Minggu, '1' = hari kerja.
    working_days TEXT NOT NULL DEFAULT '1111100',
    hourly_cost NUMERIC(20,2) NOT NULL DEFAULT 0,
    cost_center_id TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT work_centers_pkey PRIMARY KEY (id),
    CONSTRAINT work_centers_code_key UNIQUE (code),
    CONSTRAINT work_centers_hours_check CHECK (hours_per_day > 0 AND hours_per_day <= 24),
    CONSTRAINT work_centers_units_check CHECK (units BETWEEN 1 AND 100),
    CONSTRAINT work_centers_efficiency_check CHECK (efficiency_pct > 0 AND efficiency_pct <= 200),
    CONSTRAINT work_centers_days_check CHECK (working_days ~ '^[01]{7}$'),
    CONSTRAINT work_centers_cost_check CHECK (hourly_cost >= 0)
);

CREATE TABLE IF NOT EXISTS work_center_downtime (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    work_center_id TEXT,
    date DATE NOT NULL,
    hours NUMERIC(5,2) NOT NULL DEFAULT 0,
    reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT work_center_downtime_pkey PRIMARY KEY (id),
    CONSTRAINT work_center_downtime_hours_check CHECK (hours >= 0 AND hours <= 24)
);

CREATE TABLE IF NOT EXISTS bom_operations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    bom_id TEXT NOT NULL,
    op_no INTEGER NOT NULL,
    name TEXT NOT NULL,
    work_center_id TEXT NOT NULL,
    setup_minutes NUMERIC(10,2) NOT NULL DEFAULT 0,
    run_minutes NUMERIC(12,4) NOT NULL DEFAULT 0,
    notes TEXT,
    CONSTRAINT bom_operations_pkey PRIMARY KEY (id),
    CONSTRAINT bom_operations_op_key UNIQUE (bom_id, op_no),
    CONSTRAINT bom_operations_time_check CHECK (setup_minutes >= 0 AND run_minutes >= 0)
);

CREATE TABLE IF NOT EXISTS production_order_operations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    production_order_id TEXT NOT NULL,
    op_no INTEGER NOT NULL,
    name TEXT NOT NULL,
    work_center_id TEXT NOT NULL,
    setup_minutes NUMERIC(10,2) NOT NULL DEFAULT 0,
    run_minutes NUMERIC(12,4) NOT NULL DEFAULT 0,
    planned_qty NUMERIC(15,3) NOT NULL,
    planned_hours NUMERIC(12,2) NOT NULL DEFAULT 0,
    planned_start DATE,
    planned_end DATE,
    -- Pending | InProgress | Done
    status TEXT NOT NULL DEFAULT 'Pending',
    started_at TIMESTAMP(3),
    finished_at TIMESTAMP(3),
    CONSTRAINT production_order_operations_pkey PRIMARY KEY (id),
    CONSTRAINT production_order_operations_op_key UNIQUE (production_order_id, op_no),
    CONSTRAINT production_order_operations_status_check CHECK (status IN ('Pending', 'InProgress', 'Done'))
);

CREATE TABLE IF NOT EXISTS operation_reports (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    operation_id TEXT NOT NULL,
    date DATE NOT NULL,
    hours NUMERIC(10,2) NOT NULL DEFAULT 0,
    good_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    scrap_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    operator TEXT,
    notes TEXT,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT operation_reports_pkey PRIMARY KEY (id),
    CONSTRAINT operation_reports_values_check CHECK (hours >= 0 AND good_qty >= 0 AND scrap_qty >= 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS work_center_downtime_day_key ON work_center_downtime (COALESCE(work_center_id, '*'), date);
CREATE INDEX IF NOT EXISTS bom_operations_bom_id_idx ON bom_operations (bom_id);
CREATE INDEX IF NOT EXISTS production_order_operations_order_idx ON production_order_operations (production_order_id);
CREATE INDEX IF NOT EXISTS production_order_operations_wc_idx ON production_order_operations (work_center_id, planned_start);
CREATE INDEX IF NOT EXISTS operation_reports_operation_id_idx ON operation_reports (operation_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'work_center_downtime_wc_fkey') THEN
    ALTER TABLE work_center_downtime ADD CONSTRAINT work_center_downtime_wc_fkey FOREIGN KEY (work_center_id) REFERENCES work_centers(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_operations_bom_fkey') THEN
    ALTER TABLE bom_operations ADD CONSTRAINT bom_operations_bom_fkey FOREIGN KEY (bom_id) REFERENCES boms(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_operations_wc_fkey') THEN
    ALTER TABLE bom_operations ADD CONSTRAINT bom_operations_wc_fkey FOREIGN KEY (work_center_id) REFERENCES work_centers(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_operations_order_fkey') THEN
    ALTER TABLE production_order_operations ADD CONSTRAINT production_order_operations_order_fkey FOREIGN KEY (production_order_id) REFERENCES production_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_operations_wc_fkey') THEN
    ALTER TABLE production_order_operations ADD CONSTRAINT production_order_operations_wc_fkey FOREIGN KEY (work_center_id) REFERENCES work_centers(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'operation_reports_operation_fkey') THEN
    ALTER TABLE operation_reports ADD CONSTRAINT operation_reports_operation_fkey FOREIGN KEY (operation_id) REFERENCES production_order_operations(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'work_centers_cost_center_fkey')
     AND EXISTS (SELECT 1 FROM information_schema.tables WHERE table_name = 'ga_cost_centers') THEN
    ALTER TABLE work_centers ADD CONSTRAINT work_centers_cost_center_fkey FOREIGN KEY (cost_center_id) REFERENCES ga_cost_centers(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;
