-- ─────────────────────────────────────────────────────────────────────
-- Konsolidasi grup: laporan keuangan konsolidasi induk + entitas anak per periode bulanan.
--
--  * consolidation_entities         : entitas grup. Satu baris induk (is_parent; sumber = buku besar ERP ini, Rupiah).
--                                     Entitas anak: mata uang fungsional, kepemilikan %, metode Full (penuh + kepentingan
--                                     nonpengendali) atau Proportional, pihak tertaut di buku induk (untuk saldo antar
--                                     perusahaan), data akuisisi (akun investasi di buku induk, biaya investasi Rupiah,
--                                     ekuitas entitas anak saat akuisisi dalam mata uang lokal, kurs historis ekuitas).
--  * consolidation_account_maps     : kode akun entitas anak → akun grup (akun detail bagan akun ERP ini).
--  * consolidation_imports          : neraca saldo entitas anak per periode (YYYY-MM) — kepala impor.
--  * consolidation_balances         : baris neraca saldo dalam mata uang lokal: akun neraca = saldo akhir periode,
--                                     akun laba rugi = akumulasi tahun berjalan s.d. akhir periode (sebelum jurnal penutup);
--                                     counterparty_id = lawan entitas untuk saldo/transaksi antar perusahaan.
--  * consolidation_rates            : kurs penutup & rata-rata per periode per mata uang (override; bawaan diambil dari
--                                     menu Valas & Kurs).
--  * consolidation_periods          : status periode (Open / Final dengan snapshot lembar kerja).
--  * consolidation_adjustments(_lines): jurnal penyesuaian/eliminasi manual konsolidasi. Tidak pernah diposting ke buku
--                                     besar entitas mana pun.
--
-- Modul hak akses: baca dengan izin Jurnal (journal) atau Laporan (reports); ubah = hak ubah Jurnal.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–23.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS consolidation_entities (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    is_parent BOOLEAN NOT NULL DEFAULT FALSE,
    currency_code CHAR(3) NOT NULL DEFAULT 'IDR',
    ownership_pct NUMERIC(7,4) NOT NULL DEFAULT 100,
    method TEXT NOT NULL DEFAULT 'Full',
    party_id TEXT,
    investment_account_id TEXT,
    investment_cost NUMERIC(18,2),
    acquisition_date DATE,
    acquisition_equity NUMERIC(18,2),
    equity_rate NUMERIC(18,6),
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_entities_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_entities_method_check CHECK (method IN ('Full', 'Proportional')),
    CONSTRAINT consolidation_entities_pct_check CHECK (ownership_pct > 0 AND ownership_pct <= 100),
    CONSTRAINT consolidation_entities_rate_check CHECK (equity_rate IS NULL OR equity_rate > 0),
    CONSTRAINT consolidation_entities_cost_check CHECK (investment_cost IS NULL OR investment_cost >= 0),
    CONSTRAINT consolidation_entities_parent_check CHECK (NOT is_parent OR (currency_code = 'IDR' AND ownership_pct = 100 AND method = 'Full')),
    CONSTRAINT consolidation_entities_currency_fkey FOREIGN KEY (currency_code) REFERENCES currencies(code),
    CONSTRAINT consolidation_entities_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id),
    CONSTRAINT consolidation_entities_investment_fkey FOREIGN KEY (investment_account_id) REFERENCES accounts(id)
);
CREATE UNIQUE INDEX IF NOT EXISTS consolidation_entities_code_key ON consolidation_entities (upper(code));
CREATE UNIQUE INDEX IF NOT EXISTS consolidation_entities_parent_key ON consolidation_entities (is_parent) WHERE is_parent;
CREATE UNIQUE INDEX IF NOT EXISTS consolidation_entities_party_key ON consolidation_entities (party_id) WHERE party_id IS NOT NULL;

-- Entitas induk = buku ERP ini.
INSERT INTO consolidation_entities (id, code, name, is_parent, currency_code, ownership_pct, method)
SELECT 'parent', 'INDUK', COALESCE((SELECT NULLIF(trim(company_name), '') FROM company_settings WHERE slug = 'default' LIMIT 1), 'Perusahaan induk'),
       TRUE, 'IDR', 100, 'Full'
WHERE NOT EXISTS (SELECT 1 FROM consolidation_entities WHERE is_parent);
UPDATE consolidation_entities SET name = 'Perusahaan induk' WHERE is_parent AND trim(name) = '';

CREATE TABLE IF NOT EXISTS consolidation_account_maps (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    entity_id TEXT NOT NULL,
    source_code TEXT NOT NULL,
    source_name TEXT,
    account_id TEXT NOT NULL,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_account_maps_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_account_maps_entity_fkey FOREIGN KEY (entity_id) REFERENCES consolidation_entities(id) ON DELETE CASCADE,
    CONSTRAINT consolidation_account_maps_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id)
);
CREATE UNIQUE INDEX IF NOT EXISTS consolidation_account_maps_key ON consolidation_account_maps (entity_id, upper(source_code));

CREATE TABLE IF NOT EXISTS consolidation_imports (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    entity_id TEXT NOT NULL,
    period CHAR(7) NOT NULL,
    file_name TEXT,
    notes TEXT,
    line_count INTEGER NOT NULL DEFAULT 0,
    total_debit NUMERIC(18,2) NOT NULL DEFAULT 0,
    total_credit NUMERIC(18,2) NOT NULL DEFAULT 0,
    imported_by_id TEXT,
    imported_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_imports_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_imports_key UNIQUE (entity_id, period),
    CONSTRAINT consolidation_imports_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT consolidation_imports_entity_fkey FOREIGN KEY (entity_id) REFERENCES consolidation_entities(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS consolidation_imports_period_idx ON consolidation_imports (period);

CREATE TABLE IF NOT EXISTS consolidation_balances (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    import_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    source_code TEXT NOT NULL,
    source_name TEXT,
    counterparty_id TEXT,
    debit NUMERIC(18,2) NOT NULL DEFAULT 0,
    credit NUMERIC(18,2) NOT NULL DEFAULT 0,
    CONSTRAINT consolidation_balances_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_balances_line_key UNIQUE (import_id, line_no),
    CONSTRAINT consolidation_balances_amount_check CHECK (debit >= 0 AND credit >= 0),
    CONSTRAINT consolidation_balances_import_fkey FOREIGN KEY (import_id) REFERENCES consolidation_imports(id) ON DELETE CASCADE,
    CONSTRAINT consolidation_balances_counterparty_fkey FOREIGN KEY (counterparty_id) REFERENCES consolidation_entities(id)
);
CREATE INDEX IF NOT EXISTS consolidation_balances_counterparty_idx ON consolidation_balances (counterparty_id) WHERE counterparty_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS consolidation_rates (
    period CHAR(7) NOT NULL,
    currency_code CHAR(3) NOT NULL,
    closing_rate NUMERIC(18,6),
    average_rate NUMERIC(18,6),
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_rates_pkey PRIMARY KEY (period, currency_code),
    CONSTRAINT consolidation_rates_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT consolidation_rates_value_check CHECK ((closing_rate IS NULL OR closing_rate > 0) AND (average_rate IS NULL OR average_rate > 0)),
    CONSTRAINT consolidation_rates_currency_fkey FOREIGN KEY (currency_code) REFERENCES currencies(code)
);

CREATE TABLE IF NOT EXISTS consolidation_periods (
    period CHAR(7) NOT NULL,
    status TEXT NOT NULL DEFAULT 'Open',
    snapshot JSONB,
    finalized_by_id TEXT,
    finalized_at TIMESTAMP(3),
    reopen_reason TEXT,
    reopened_by_id TEXT,
    reopened_at TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_periods_pkey PRIMARY KEY (period),
    CONSTRAINT consolidation_periods_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT consolidation_periods_status_check CHECK (status IN ('Open', 'Final')),
    CONSTRAINT consolidation_periods_snapshot_check CHECK (status = 'Open' OR snapshot IS NOT NULL)
);

CREATE TABLE IF NOT EXISTS consolidation_adjustments (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    adj_number TEXT NOT NULL,
    period CHAR(7) NOT NULL,
    kind TEXT NOT NULL DEFAULT 'Adjustment',
    description TEXT NOT NULL,
    entity_id TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT consolidation_adjustments_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_adjustments_number_key UNIQUE (adj_number),
    CONSTRAINT consolidation_adjustments_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT consolidation_adjustments_kind_check CHECK (kind IN ('Elimination', 'Adjustment', 'Reclass')),
    CONSTRAINT consolidation_adjustments_entity_fkey FOREIGN KEY (entity_id) REFERENCES consolidation_entities(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS consolidation_adjustments_period_idx ON consolidation_adjustments (period);

CREATE TABLE IF NOT EXISTS consolidation_adjustment_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    adjustment_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    account_id TEXT,
    special_line TEXT,
    description TEXT,
    debit NUMERIC(18,2) NOT NULL DEFAULT 0,
    credit NUMERIC(18,2) NOT NULL DEFAULT 0,
    CONSTRAINT consolidation_adjustment_lines_pkey PRIMARY KEY (id),
    CONSTRAINT consolidation_adjustment_lines_key UNIQUE (adjustment_id, line_no),
    CONSTRAINT consolidation_adjustment_lines_target_check CHECK ((account_id IS NULL) <> (special_line IS NULL)),
    CONSTRAINT consolidation_adjustment_lines_special_check CHECK (special_line IS NULL OR special_line IN ('GOODWILL', 'NCI', 'CTA', 'NCI_PROFIT')),
    CONSTRAINT consolidation_adjustment_lines_amount_check CHECK (debit >= 0 AND credit >= 0 AND (debit = 0 OR credit = 0) AND (debit > 0 OR credit > 0)),
    CONSTRAINT consolidation_adjustment_lines_adjustment_fkey FOREIGN KEY (adjustment_id) REFERENCES consolidation_adjustments(id) ON DELETE CASCADE,
    CONSTRAINT consolidation_adjustment_lines_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id)
);
