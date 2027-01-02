-- ─────────────────────────────────────────────────────────────────────
-- Peningkatan mutu: ketidaksesuaian & MRB, FMEA, inspeksi artikel pertama (FAI).
--
--  * ncr_reports         : laporan ketidaksesuaian (NCR) dari pemeriksaan QC gagal/bersyarat, keluhan pelanggan, atau
--                          temuan internal. Alur: Open → Review (dewan MRB memberi rekomendasi) → Dispositioned (keputusan:
--                          pakai apa adanya, perbaiki, retur ke pemasok, buang) → Closed (akar masalah & tindakan
--                          perbaikan/pencegahan terverifikasi). NCR dari pemeriksaan ikut menulis disposisi pemeriksaannya
--                          sehingga tahanan QC lepas.
--  * ncr_reviews         : rekomendasi anggota MRB per NCR.
--  * fmea_documents/rows : FMEA proses/desain; RPN = keparahan × kejadian × deteksi (1–10), RPN setelah tindakan.
--  * fai_reports/chars   : inspeksi artikel pertama per barang (× pemasok): karakteristik dengan batas & hasil ukur;
--                          Disetujui hanya bila semua karakteristik lolos.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–22.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS ncr_reports (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    ncr_number TEXT NOT NULL,
    date DATE NOT NULL,
    -- Inspection | Customer | Internal
    source TEXT NOT NULL,
    inspection_id TEXT,
    item_id TEXT NOT NULL,
    warehouse_id TEXT,
    party_id TEXT,
    quantity NUMERIC(15,3) NOT NULL,
    defect TEXT NOT NULL,
    description TEXT,
    -- Minor | Major | Critical
    severity TEXT NOT NULL DEFAULT 'Major',
    -- Open | Review | Dispositioned | Closed | Cancelled
    status TEXT NOT NULL DEFAULT 'Open',
    disposition TEXT,
    disposition_note TEXT,
    decided_by_id TEXT,
    decided_at TIMESTAMP(3),
    root_cause TEXT,
    corrective_action TEXT,
    preventive_action TEXT,
    action_owner TEXT,
    action_due DATE,
    closed_by_id TEXT,
    closed_at TIMESTAMP(3),
    cancel_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ncr_reports_pkey PRIMARY KEY (id),
    CONSTRAINT ncr_reports_number_key UNIQUE (ncr_number),
    CONSTRAINT ncr_reports_source_check CHECK (source IN ('Inspection', 'Customer', 'Internal')),
    CONSTRAINT ncr_reports_severity_check CHECK (severity IN ('Minor', 'Major', 'Critical')),
    CONSTRAINT ncr_reports_status_check CHECK (status IN ('Open', 'Review', 'Dispositioned', 'Closed', 'Cancelled')),
    CONSTRAINT ncr_reports_disposition_check CHECK (disposition IS NULL OR disposition IN ('UseAsIs', 'Rework', 'ReturnToSupplier', 'Scrap')),
    CONSTRAINT ncr_reports_qty_check CHECK (quantity > 0)
);
-- Satu NCR aktif per pemeriksaan.
CREATE UNIQUE INDEX IF NOT EXISTS ncr_reports_inspection_key ON ncr_reports (inspection_id) WHERE inspection_id IS NOT NULL AND status <> 'Cancelled';

CREATE TABLE IF NOT EXISTS ncr_reviews (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    ncr_id TEXT NOT NULL,
    reviewer_id TEXT NOT NULL,
    recommendation TEXT NOT NULL,
    comment TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ncr_reviews_pkey PRIMARY KEY (id),
    CONSTRAINT ncr_reviews_reviewer_key UNIQUE (ncr_id, reviewer_id),
    CONSTRAINT ncr_reviews_recommendation_check CHECK (recommendation IN ('UseAsIs', 'Rework', 'ReturnToSupplier', 'Scrap'))
);

CREATE TABLE IF NOT EXISTS fmea_documents (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fmea_number TEXT NOT NULL,
    title TEXT NOT NULL,
    -- Process | Design
    fmea_type TEXT NOT NULL DEFAULT 'Process',
    item_id TEXT,
    process_name TEXT,
    team TEXT,
    -- Draft | Active | Archived
    status TEXT NOT NULL DEFAULT 'Draft',
    action_threshold INTEGER NOT NULL DEFAULT 100,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fmea_documents_pkey PRIMARY KEY (id),
    CONSTRAINT fmea_documents_number_key UNIQUE (fmea_number),
    CONSTRAINT fmea_documents_type_check CHECK (fmea_type IN ('Process', 'Design')),
    CONSTRAINT fmea_documents_status_check CHECK (status IN ('Draft', 'Active', 'Archived')),
    CONSTRAINT fmea_documents_threshold_check CHECK (action_threshold BETWEEN 1 AND 1000)
);

CREATE TABLE IF NOT EXISTS fmea_rows (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fmea_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    step TEXT NOT NULL,
    failure_mode TEXT NOT NULL,
    effect TEXT,
    cause TEXT,
    controls TEXT,
    severity INTEGER NOT NULL,
    occurrence INTEGER NOT NULL,
    detection INTEGER NOT NULL,
    action TEXT,
    action_owner TEXT,
    action_due DATE,
    action_taken TEXT,
    new_severity INTEGER,
    new_occurrence INTEGER,
    new_detection INTEGER,
    CONSTRAINT fmea_rows_pkey PRIMARY KEY (id),
    CONSTRAINT fmea_rows_sod_check CHECK (severity BETWEEN 1 AND 10 AND occurrence BETWEEN 1 AND 10 AND detection BETWEEN 1 AND 10),
    CONSTRAINT fmea_rows_new_sod_check CHECK ((new_severity IS NULL OR new_severity BETWEEN 1 AND 10)
        AND (new_occurrence IS NULL OR new_occurrence BETWEEN 1 AND 10) AND (new_detection IS NULL OR new_detection BETWEEN 1 AND 10))
);

CREATE TABLE IF NOT EXISTS fai_reports (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fai_number TEXT NOT NULL,
    date DATE NOT NULL,
    item_id TEXT NOT NULL,
    party_id TEXT,
    -- NewPart | NewSupplier | DesignChange | ProcessChange | Requalification
    reason TEXT NOT NULL,
    reference TEXT,
    -- Draft | Approved | Rejected
    status TEXT NOT NULL DEFAULT 'Draft',
    decided_by_id TEXT,
    decided_at TIMESTAMP(3),
    decision_note TEXT,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fai_reports_pkey PRIMARY KEY (id),
    CONSTRAINT fai_reports_number_key UNIQUE (fai_number),
    CONSTRAINT fai_reports_reason_check CHECK (reason IN ('NewPart', 'NewSupplier', 'DesignChange', 'ProcessChange', 'Requalification')),
    CONSTRAINT fai_reports_status_check CHECK (status IN ('Draft', 'Approved', 'Rejected'))
);

CREATE TABLE IF NOT EXISTS fai_characteristics (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fai_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    characteristic TEXT NOT NULL,
    specification TEXT,
    min_value NUMERIC(18,4),
    max_value NUMERIC(18,4),
    unit TEXT,
    measured_value NUMERIC(18,4),
    measured_text TEXT,
    -- Pass | Fail (NULL = belum diukur)
    result TEXT,
    notes TEXT,
    CONSTRAINT fai_characteristics_pkey PRIMARY KEY (id),
    CONSTRAINT fai_characteristics_result_check CHECK (result IS NULL OR result IN ('Pass', 'Fail'))
);

CREATE INDEX IF NOT EXISTS ncr_reports_status_idx ON ncr_reports (status, date);
CREATE INDEX IF NOT EXISTS ncr_reports_item_idx ON ncr_reports (item_id);
CREATE INDEX IF NOT EXISTS fmea_rows_fmea_idx ON fmea_rows (fmea_id);
CREATE INDEX IF NOT EXISTS fai_reports_item_idx ON fai_reports (item_id, party_id);
CREATE INDEX IF NOT EXISTS fai_characteristics_fai_idx ON fai_characteristics (fai_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ncr_reports_item_fkey') THEN
    ALTER TABLE ncr_reports ADD CONSTRAINT ncr_reports_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ncr_reports_inspection_fkey') THEN
    ALTER TABLE ncr_reports ADD CONSTRAINT ncr_reports_inspection_fkey FOREIGN KEY (inspection_id) REFERENCES qc_inspections(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ncr_reports_party_fkey') THEN
    ALTER TABLE ncr_reports ADD CONSTRAINT ncr_reports_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ncr_reports_wh_fkey') THEN
    ALTER TABLE ncr_reports ADD CONSTRAINT ncr_reports_wh_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ncr_reviews_ncr_fkey') THEN
    ALTER TABLE ncr_reviews ADD CONSTRAINT ncr_reviews_ncr_fkey FOREIGN KEY (ncr_id) REFERENCES ncr_reports(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fmea_documents_item_fkey') THEN
    ALTER TABLE fmea_documents ADD CONSTRAINT fmea_documents_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fmea_rows_fmea_fkey') THEN
    ALTER TABLE fmea_rows ADD CONSTRAINT fmea_rows_fmea_fkey FOREIGN KEY (fmea_id) REFERENCES fmea_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fai_reports_item_fkey') THEN
    ALTER TABLE fai_reports ADD CONSTRAINT fai_reports_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fai_reports_party_fkey') THEN
    ALTER TABLE fai_reports ADD CONSTRAINT fai_reports_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fai_characteristics_fai_fkey') THEN
    ALTER TABLE fai_characteristics ADD CONSTRAINT fai_characteristics_fai_fkey FOREIGN KEY (fai_id) REFERENCES fai_reports(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
