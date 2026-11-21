-- ─────────────────────────────────────────────────────────────────────
-- Izin kerja (permit to work) dengan isolasi energi (LOTO) & uji gas, dan pemantauan kondisi mesin
-- (padanan IFS "Work Permit / Permit Type / Isolation", dan "Measurement / Condition Based Maintenance").
--
--  * ga_work_permits            : izin kerja PTW-YYYYMM-NNNN untuk work order (atau pekerjaan lepas) di aset. Jenis
--                                 pekerjaan (work_types, dipisah koma): HOT_WORK, CONFINED_SPACE, ELECTRICAL, HEIGHT,
--                                 EXCAVATION, GENERAL. Masa berlaku maks. 7 hari.
--                                 Status: Draft → Issued (diterbitkan pemegang kapabilitas maintenance.permit_issue)
--                                 ⇄ Suspended → HandedBack (pekerjaan selesai, diserahkan kembali) → Closed; atau Cancelled.
--                                 "Kedaluwarsa" = Issued yang lewat valid_to (diturunkan saat dibaca).
--  * ga_work_permit_checks      : langkah pengamanan (bawaan per jenis pekerjaan + tambahan); wajib diperiksa semua
--                                 sebelum terbit.
--  * ga_work_permit_isolations  : titik isolasi energi (LOTO): dipasang (nomor gembok/tag), diverifikasi energi nol,
--                                 dilepas setelah izin diserahkan kembali. Izin hanya terbit bila semua titik terpasang &
--                                 terverifikasi; ditutup bila semua titik sudah dilepas.
--  * ga_work_permit_gas_tests   : uji gas (O2, LEL, H2S, CO). Wajib untuk pekerjaan panas & ruang terbatas: hasil
--                                 terakhir lulus dan paling lama 4 jam sebelum terbit/dilanjutkan. Uji gagal saat izin
--                                 aktif → izin otomatis ditangguhkan.
--  * ga_work_permit_events      : riwayat izin (dibuat, terbit, tangguh, lanjut, perpanjang, serah kembali, tutup, batal).
--  * ga_work_orders.permit_required: WO wajib izin kerja. WO yang wajib izin / punya izin hanya bisa dimulai bila semua
--                                 izinnya terbit & berlaku; WO tidak bisa ditutup/dibatalkan selama izinnya belum ditutup.
--  * ga_condition_points        : titik pemantauan kondisi per aset (getaran, suhu, tekanan, arus, ketebalan, analisis
--                                 oli, lainnya) dengan batas waspada & alarm bawah/atas dan interval pembacaan.
--  * ga_condition_readings      : pembacaan; status Normal/Warning/Alarm dievaluasi saat dicatat. Alarm pada titik dengan
--                                 auto_work_order → WO korektif otomatis (bila belum ada WO terbuka dari titik itu) dan
--                                 notifikasi condition_alarm ke pemegang hak ubah pemeliharaan.
--
-- Modul hak akses: Pemeliharaan (ga_maintenance). Menerbitkan, melanjutkan, memperpanjang, menutup, dan membatalkan izin
-- yang sudah terbit butuh kapabilitas maintenance.permit_issue.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–27.
-- ─────────────────────────────────────────────────────────────────────

ALTER TABLE ga_work_orders ADD COLUMN IF NOT EXISTS permit_required BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS ga_work_permits (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    permit_number TEXT NOT NULL,
    work_order_id TEXT,
    asset_id TEXT,
    title TEXT NOT NULL,
    location TEXT,
    work_types TEXT NOT NULL,
    hazards TEXT,
    valid_from TIMESTAMP(3) NOT NULL,
    valid_to TIMESTAMP(3) NOT NULL,
    receiver_name TEXT NOT NULL,
    receiver_user_id TEXT,
    contractor TEXT,
    crew_count INTEGER,
    status TEXT NOT NULL DEFAULT 'Draft',
    issued_by_id TEXT,
    issued_at TIMESTAMP(3),
    suspended_at TIMESTAMP(3),
    suspend_reason TEXT,
    handed_back_at TIMESTAMP(3),
    handed_back_by_id TEXT,
    handback_notes TEXT,
    closed_at TIMESTAMP(3),
    closed_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    cancelled_by_id TEXT,
    cancel_reason TEXT,
    notes TEXT,
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ga_work_permits_pkey PRIMARY KEY (id),
    CONSTRAINT ga_work_permits_number_key UNIQUE (permit_number),
    CONSTRAINT ga_work_permits_status_check CHECK (status IN ('Draft', 'Issued', 'Suspended', 'HandedBack', 'Closed', 'Cancelled')),
    CONSTRAINT ga_work_permits_validity_check CHECK (valid_to > valid_from),
    CONSTRAINT ga_work_permits_crew_check CHECK (crew_count IS NULL OR crew_count > 0)
);

CREATE INDEX IF NOT EXISTS ga_work_permits_wo_idx ON ga_work_permits (work_order_id);
CREATE INDEX IF NOT EXISTS ga_work_permits_asset_idx ON ga_work_permits (asset_id);
CREATE INDEX IF NOT EXISTS ga_work_permits_status_idx ON ga_work_permits (status);

CREATE TABLE IF NOT EXISTS ga_work_permit_checks (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    permit_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    label TEXT NOT NULL,
    -- jenis pekerjaan asal langkah bawaan; NULL = langkah tambahan
    work_type TEXT,
    is_required BOOLEAN NOT NULL DEFAULT TRUE,
    confirmed_by_id TEXT,
    confirmed_at TIMESTAMP(3),
    CONSTRAINT ga_work_permit_checks_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS ga_work_permit_checks_permit_idx ON ga_work_permit_checks (permit_id, seq);

CREATE TABLE IF NOT EXISTS ga_work_permit_isolations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    permit_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    point TEXT NOT NULL,
    energy_type TEXT NOT NULL,
    method TEXT,
    lock_number TEXT,
    isolated_by_id TEXT,
    isolated_at TIMESTAMP(3),
    verified_by_id TEXT,
    verified_at TIMESTAMP(3),
    removed_by_id TEXT,
    removed_at TIMESTAMP(3),
    CONSTRAINT ga_work_permit_isolations_pkey PRIMARY KEY (id),
    CONSTRAINT ga_work_permit_isolations_energy_check CHECK (energy_type IN ('Electrical', 'Mechanical', 'Hydraulic', 'Pneumatic',
        'Thermal', 'Chemical', 'Gravity', 'Other'))
);

CREATE INDEX IF NOT EXISTS ga_work_permit_isolations_permit_idx ON ga_work_permit_isolations (permit_id, seq);

CREATE TABLE IF NOT EXISTS ga_work_permit_gas_tests (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    permit_id TEXT NOT NULL,
    tested_at TIMESTAMP(3) NOT NULL,
    o2_pct NUMERIC(5,2) NOT NULL,
    lel_pct NUMERIC(5,2) NOT NULL,
    h2s_ppm NUMERIC(8,2) NOT NULL,
    co_ppm NUMERIC(8,2) NOT NULL,
    passed BOOLEAN NOT NULL,
    notes TEXT,
    tested_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ga_work_permit_gas_tests_pkey PRIMARY KEY (id),
    CONSTRAINT ga_work_permit_gas_tests_range_check CHECK (o2_pct >= 0 AND o2_pct <= 100 AND lel_pct >= 0 AND lel_pct <= 100
        AND h2s_ppm >= 0 AND co_ppm >= 0)
);

CREATE INDEX IF NOT EXISTS ga_work_permit_gas_tests_permit_idx ON ga_work_permit_gas_tests (permit_id, tested_at DESC);

CREATE TABLE IF NOT EXISTS ga_work_permit_events (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    permit_id TEXT NOT NULL,
    event TEXT NOT NULL,
    notes TEXT,
    actor_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ga_work_permit_events_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS ga_work_permit_events_permit_idx ON ga_work_permit_events (permit_id, created_at);

CREATE TABLE IF NOT EXISTS ga_condition_points (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    asset_id TEXT NOT NULL,
    name TEXT NOT NULL,
    parameter TEXT NOT NULL,
    unit TEXT NOT NULL,
    warning_low NUMERIC(14,4),
    warning_high NUMERIC(14,4),
    alarm_low NUMERIC(14,4),
    alarm_high NUMERIC(14,4),
    interval_days INTEGER,
    auto_work_order BOOLEAN NOT NULL DEFAULT TRUE,
    wo_priority TEXT NOT NULL DEFAULT 'HIGH',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ga_condition_points_pkey PRIMARY KEY (id),
    CONSTRAINT ga_condition_points_parameter_check CHECK (parameter IN ('Vibration', 'Temperature', 'Pressure', 'Current',
        'Thickness', 'OilAnalysis', 'Other')),
    CONSTRAINT ga_condition_points_priority_check CHECK (wo_priority IN ('MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT ga_condition_points_interval_check CHECK (interval_days IS NULL OR interval_days > 0)
);

CREATE INDEX IF NOT EXISTS ga_condition_points_asset_idx ON ga_condition_points (asset_id);

CREATE TABLE IF NOT EXISTS ga_condition_readings (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    point_id TEXT NOT NULL,
    reading_at TIMESTAMP(3) NOT NULL,
    value NUMERIC(14,4) NOT NULL,
    status TEXT NOT NULL,
    notes TEXT,
    work_order_id TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ga_condition_readings_pkey PRIMARY KEY (id),
    CONSTRAINT ga_condition_readings_status_check CHECK (status IN ('Normal', 'Warning', 'Alarm'))
);

CREATE INDEX IF NOT EXISTS ga_condition_readings_point_idx ON ga_condition_readings (point_id, reading_at DESC);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permits_wo_fkey') THEN
    ALTER TABLE ga_work_permits ADD CONSTRAINT ga_work_permits_wo_fkey FOREIGN KEY (work_order_id) REFERENCES ga_work_orders(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permits_asset_fkey') THEN
    ALTER TABLE ga_work_permits ADD CONSTRAINT ga_work_permits_asset_fkey FOREIGN KEY (asset_id) REFERENCES ga_assets(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permits_receiver_fkey') THEN
    ALTER TABLE ga_work_permits ADD CONSTRAINT ga_work_permits_receiver_fkey FOREIGN KEY (receiver_user_id) REFERENCES users(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permit_checks_permit_fkey') THEN
    ALTER TABLE ga_work_permit_checks ADD CONSTRAINT ga_work_permit_checks_permit_fkey FOREIGN KEY (permit_id) REFERENCES ga_work_permits(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permit_isolations_permit_fkey') THEN
    ALTER TABLE ga_work_permit_isolations ADD CONSTRAINT ga_work_permit_isolations_permit_fkey FOREIGN KEY (permit_id) REFERENCES ga_work_permits(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permit_gas_tests_permit_fkey') THEN
    ALTER TABLE ga_work_permit_gas_tests ADD CONSTRAINT ga_work_permit_gas_tests_permit_fkey FOREIGN KEY (permit_id) REFERENCES ga_work_permits(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_work_permit_events_permit_fkey') THEN
    ALTER TABLE ga_work_permit_events ADD CONSTRAINT ga_work_permit_events_permit_fkey FOREIGN KEY (permit_id) REFERENCES ga_work_permits(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_condition_points_asset_fkey') THEN
    ALTER TABLE ga_condition_points ADD CONSTRAINT ga_condition_points_asset_fkey FOREIGN KEY (asset_id) REFERENCES ga_assets(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_condition_readings_point_fkey') THEN
    ALTER TABLE ga_condition_readings ADD CONSTRAINT ga_condition_readings_point_fkey FOREIGN KEY (point_id) REFERENCES ga_condition_points(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ga_condition_readings_wo_fkey') THEN
    ALTER TABLE ga_condition_readings ADD CONSTRAINT ga_condition_readings_wo_fkey FOREIGN KEY (work_order_id) REFERENCES ga_work_orders(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;
