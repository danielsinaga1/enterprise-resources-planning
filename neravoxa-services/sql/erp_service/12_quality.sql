-- ─────────────────────────────────────────────────────────────────────
-- Pemeriksaan mutu (QC): rencana pemeriksaan per item & tahap, pemeriksaan penerimaan barang (STT) dan hasil produksi.
--
--  * qc_settings          : aktif/tidak dan tanggal mulai (gerakan sebelum tanggal ini tidak masuk daftar periksa).
--  * qc_plans             : rencana pemeriksaan per item × tahap (Receipt = penerimaan STT, Production = hasil produksi).
--  * qc_plan_params       : parameter rencana: angka dengan batas min/maks & satuan, lolos/gagal, atau teks; wajib/tidak.
--  * qc_inspections       : pemeriksaan per gerakan stok masuk (STT / hasil produksi): sampel, hasil (Passed | Failed |
--                           Conditional), kuantitas diterima/ditolak, lot (bila Lot & Rak aktif), dan tindak lanjut
--                           ketidaksesuaian (disposisi: ReturnToSupplier | Rework | Scrap | UseAsIs).
--  * qc_inspection_results: nilai per parameter (salinan spesifikasi saat diperiksa) dan lolos/tidaknya.
--
-- Hasil QC tidak memindahkan stok: retur pemasok, pengerjaan ulang, atau pemusnahan dicatat lewat modulnya masing-masing.
-- Modul hak akses baru "quality" mewarisi hak modul Stok & Gudang (inventory) satu kali.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–11.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS qc_settings (
    id TEXT NOT NULL DEFAULT 'default',
    is_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    start_date DATE,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT qc_settings_pkey PRIMARY KEY (id)
);

INSERT INTO qc_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM qc_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS qc_plans (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    stage TEXT NOT NULL,
    name TEXT,
    sample_note TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT qc_plans_pkey PRIMARY KEY (id),
    CONSTRAINT qc_plans_item_stage_key UNIQUE (item_id, stage),
    CONSTRAINT qc_plans_stage_check CHECK (stage IN ('Receipt', 'Production'))
);

CREATE TABLE IF NOT EXISTS qc_plan_params (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    plan_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    name TEXT NOT NULL,
    kind TEXT NOT NULL,
    min_value NUMERIC(18,4),
    max_value NUMERIC(18,4),
    unit TEXT,
    is_required BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT qc_plan_params_pkey PRIMARY KEY (id),
    CONSTRAINT qc_plan_params_kind_check CHECK (kind IN ('Numeric', 'PassFail', 'Text'))
);

CREATE TABLE IF NOT EXISTS qc_inspections (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    inspection_number TEXT NOT NULL,
    stage TEXT NOT NULL,
    stock_movement_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    warehouse_id TEXT,
    lot_id TEXT,
    quantity NUMERIC(15,3) NOT NULL,
    sample_qty NUMERIC(15,3),
    result TEXT NOT NULL,
    accepted_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    rejected_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    disposition TEXT,
    disposition_note TEXT,
    notes TEXT,
    inspected_at TIMESTAMP(3) NOT NULL,
    inspected_by_id TEXT NOT NULL,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    cancel_reason TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT qc_inspections_pkey PRIMARY KEY (id),
    CONSTRAINT qc_inspections_number_key UNIQUE (inspection_number),
    CONSTRAINT qc_inspections_stage_check CHECK (stage IN ('Receipt', 'Production')),
    CONSTRAINT qc_inspections_result_check CHECK (result IN ('Passed', 'Failed', 'Conditional')),
    CONSTRAINT qc_inspections_disposition_check CHECK (disposition IS NULL OR disposition IN ('ReturnToSupplier', 'Rework', 'Scrap', 'UseAsIs'))
);

CREATE TABLE IF NOT EXISTS qc_inspection_results (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    inspection_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    param_id TEXT,
    name TEXT NOT NULL,
    kind TEXT NOT NULL,
    min_value NUMERIC(18,4),
    max_value NUMERIC(18,4),
    unit TEXT,
    is_required BOOLEAN NOT NULL DEFAULT TRUE,
    value_numeric NUMERIC(18,4),
    value_pass BOOLEAN,
    value_text TEXT,
    passed BOOLEAN,
    CONSTRAINT qc_inspection_results_pkey PRIMARY KEY (id)
);

-- Satu pemeriksaan aktif per gerakan stok.
CREATE UNIQUE INDEX IF NOT EXISTS qc_inspections_movement_active_idx ON qc_inspections (stock_movement_id) WHERE is_cancelled = FALSE;
CREATE INDEX IF NOT EXISTS qc_inspections_item_idx ON qc_inspections (item_id);
CREATE INDEX IF NOT EXISTS qc_inspections_inspected_at_idx ON qc_inspections (inspected_at);
CREATE INDEX IF NOT EXISTS qc_inspections_lot_idx ON qc_inspections (lot_id);
CREATE INDEX IF NOT EXISTS qc_plan_params_plan_idx ON qc_plan_params (plan_id);
CREATE INDEX IF NOT EXISTS qc_inspection_results_inspection_idx ON qc_inspection_results (inspection_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_plans_item_id_fkey') THEN
    ALTER TABLE qc_plans ADD CONSTRAINT qc_plans_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_plan_params_plan_id_fkey') THEN
    ALTER TABLE qc_plan_params ADD CONSTRAINT qc_plan_params_plan_id_fkey FOREIGN KEY (plan_id) REFERENCES qc_plans(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_inspections_movement_id_fkey') THEN
    ALTER TABLE qc_inspections ADD CONSTRAINT qc_inspections_movement_id_fkey FOREIGN KEY (stock_movement_id) REFERENCES stock_movements(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_inspections_item_id_fkey') THEN
    ALTER TABLE qc_inspections ADD CONSTRAINT qc_inspections_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_inspections_lot_id_fkey') THEN
    ALTER TABLE qc_inspections ADD CONSTRAINT qc_inspections_lot_id_fkey FOREIGN KEY (lot_id) REFERENCES inventory_lots(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'qc_inspection_results_inspection_id_fkey') THEN
    ALTER TABLE qc_inspection_results ADD CONSTRAINT qc_inspection_results_inspection_id_fkey FOREIGN KEY (inspection_id) REFERENCES qc_inspections(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Hak akses modul baru "quality" (Mutu / QC) disalin dari modul Stok & Gudang, satu kali.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'quality', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'inventory'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'quality')
ON CONFLICT (role_id, module) DO NOTHING;
