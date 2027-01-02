-- ─────────────────────────────────────────────────────────────────────
-- Kontrak pembelian & subkontrak (padanan IFS "Purchase Agreement" / blanket order, dan "Subcontract" dengan BOQ,
-- sertifikat progres, retensi, dan adendum).
--
--  * purchase_contracts (+lines) : kontrak KTR-YYYYMM-NNNN dengan pemasok, masa berlaku, status Draft → Active →
--                                  Closed / Terminated ("Kedaluwarsa" = Active lewat end_date, diturunkan saat dibaca).
--      - Supply (kontrak payung) : baris barang/jasa × harga kontrak × kuantitas komitmen (kosong = tanpa batas), plafon
--                                  nilai opsional. PO "call-off" dibuat dari kontrak; baris PO menautkan contract_line_id.
--                                  Pemakaian = kuantitas baris PO non-batal (PO yang ditutup = kuantitas diterima). Baris
--                                  PO tertaut divalidasi: kontrak Active & tanggal PO dalam masa berlaku, pemasok sama,
--                                  harga ≤ harga kontrak, kuantitas ≤ sisa komitmen, total ≤ plafon.
--      - Work (subkontrak)       : BOQ (uraian × kuantitas × tarif), retensi %, PPN %, PPh %, akun beban/aset (per baris
--                                  boleh beda), akun Hutang Retensi.
--  * purchase_contract_certificates (+lines): sertifikat progres BAP-YYYYMM-NNNN — kuantitas kumulatif per baris BOQ;
--                                  nilai periode = kumulatif − sertifikat sebelumnya; retensi = nilai × retensi %. Disahkan
--                                  → invoice pembelian (baris jasa per BOQ + baris retensi negatif ke Hutang Retensi), jadi
--                                  PPN/PPh, hutang usaha, dan pembayaran mengikuti alur invoice pembelian biasa. Hanya
--                                  sertifikat sah terakhir yang bisa dibatalkan (invoice-nya ikut dibatalkan).
--  * purchase_contract_retention_releases: pelepasan retensi → invoice pembelian (Hutang Retensi → Hutang Usaha).
--  * purchase_contract_amendments: adendum kontrak aktif — perubahan BOQ/harga/masa berlaku dengan alasan dan
--                                  ringkasan sebelum → sesudah (kuantitas BOQ tidak boleh di bawah yang sudah disahkan).
--  * purchase_contract_settings  : akun Hutang Retensi bawaan (2.2.9 dibuat bila nomornya belum dipakai).
--
-- Modul hak akses: Purchase Order (purchase_order). Mengaktifkan, menutup, mengakhiri, adendum, mengesahkan sertifikat,
-- dan melepas retensi butuh kapabilitas purchase.contract_manage.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–28.
-- ─────────────────────────────────────────────────────────────────────

INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'Hutang Retensi', '2.2.9', 'LIABILITY', 'LIABILITY', FALSE, TRUE, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = '2.2'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '2.2')
ON CONFLICT (account_number) DO NOTHING;

CREATE TABLE IF NOT EXISTS purchase_contract_settings (
    id TEXT NOT NULL DEFAULT 'default',
    retention_account_id TEXT,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT purchase_contract_settings_pkey PRIMARY KEY (id)
);

INSERT INTO purchase_contract_settings (id, retention_account_id)
SELECT 'default', (SELECT id FROM accounts WHERE account_number = '2.2.9' AND name ILIKE '%retensi%' AND NOT is_group)
WHERE NOT EXISTS (SELECT 1 FROM purchase_contract_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS purchase_contracts (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    contract_number TEXT NOT NULL,
    kind TEXT NOT NULL,
    party_id TEXT NOT NULL,
    title TEXT NOT NULL,
    reference_no TEXT,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    status TEXT NOT NULL DEFAULT 'Draft',
    value_cap NUMERIC(18,2),
    payment_term_days INTEGER,
    retention_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    tax_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    pph_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    expense_account_id TEXT,
    retention_account_id TEXT,
    notes TEXT,
    activated_at TIMESTAMP(3),
    activated_by_id TEXT,
    closed_at TIMESTAMP(3),
    closed_by_id TEXT,
    terminated_at TIMESTAMP(3),
    terminated_by_id TEXT,
    termination_reason TEXT,
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT purchase_contracts_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_contracts_number_key UNIQUE (contract_number),
    CONSTRAINT purchase_contracts_kind_check CHECK (kind IN ('Supply', 'Work')),
    CONSTRAINT purchase_contracts_status_check CHECK (status IN ('Draft', 'Active', 'Closed', 'Terminated')),
    CONSTRAINT purchase_contracts_dates_check CHECK (end_date >= start_date),
    CONSTRAINT purchase_contracts_pct_check CHECK (retention_pct >= 0 AND retention_pct <= 50 AND tax_pct >= 0 AND tax_pct <= 100
        AND pph_pct >= 0 AND pph_pct <= 100),
    CONSTRAINT purchase_contracts_cap_check CHECK (value_cap IS NULL OR value_cap > 0),
    CONSTRAINT purchase_contracts_term_check CHECK (payment_term_days IS NULL OR (payment_term_days >= 0 AND payment_term_days <= 365))
);

CREATE INDEX IF NOT EXISTS purchase_contracts_party_idx ON purchase_contracts (party_id);
CREATE INDEX IF NOT EXISTS purchase_contracts_status_idx ON purchase_contracts (status);

CREATE TABLE IF NOT EXISTS purchase_contract_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    contract_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    inventory_item_id TEXT,
    service_item_id TEXT,
    description TEXT NOT NULL,
    unit TEXT NOT NULL,
    -- Supply: kuantitas komitmen (NULL = tanpa batas); Work: kuantitas BOQ.
    quantity NUMERIC(15,3),
    rate NUMERIC(15,2) NOT NULL,
    account_id TEXT,
    notes TEXT,
    CONSTRAINT purchase_contract_lines_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_contract_lines_qty_check CHECK (quantity IS NULL OR quantity > 0),
    CONSTRAINT purchase_contract_lines_rate_check CHECK (rate >= 0),
    CONSTRAINT purchase_contract_lines_item_check CHECK (inventory_item_id IS NULL OR service_item_id IS NULL)
);

CREATE INDEX IF NOT EXISTS purchase_contract_lines_contract_idx ON purchase_contract_lines (contract_id, line_no);

ALTER TABLE purchase_order_items ADD COLUMN IF NOT EXISTS contract_line_id TEXT;
CREATE INDEX IF NOT EXISTS purchase_order_items_contract_line_idx ON purchase_order_items (contract_line_id);

CREATE TABLE IF NOT EXISTS purchase_contract_certificates (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    contract_id TEXT NOT NULL,
    cert_number TEXT NOT NULL,
    seq INTEGER NOT NULL,
    cert_date DATE NOT NULL,
    status TEXT NOT NULL DEFAULT 'Draft',
    gross_to_date NUMERIC(18,2) NOT NULL DEFAULT 0,
    previous_gross NUMERIC(18,2) NOT NULL DEFAULT 0,
    gross_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    retention_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    notes TEXT,
    invoice_id TEXT,
    certified_by_id TEXT,
    certified_at TIMESTAMP(3),
    cancelled_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    cancel_reason TEXT,
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT purchase_contract_certificates_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_contract_certificates_number_key UNIQUE (cert_number),
    CONSTRAINT purchase_contract_certificates_status_check CHECK (status IN ('Draft', 'Certified', 'Cancelled'))
);

-- Paling banyak satu sertifikat Draft per kontrak.
CREATE UNIQUE INDEX IF NOT EXISTS purchase_contract_certificates_draft_idx ON purchase_contract_certificates (contract_id) WHERE status = 'Draft';
CREATE INDEX IF NOT EXISTS purchase_contract_certificates_contract_idx ON purchase_contract_certificates (contract_id, seq);

CREATE TABLE IF NOT EXISTS purchase_contract_certificate_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    certificate_id TEXT NOT NULL,
    contract_line_id TEXT NOT NULL,
    qty_to_date NUMERIC(15,3) NOT NULL,
    amount_to_date NUMERIC(18,2) NOT NULL,
    previous_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    CONSTRAINT purchase_contract_certificate_lines_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_contract_certificate_lines_qty_check CHECK (qty_to_date >= 0)
);

CREATE UNIQUE INDEX IF NOT EXISTS purchase_contract_certificate_lines_uniq ON purchase_contract_certificate_lines (certificate_id, contract_line_id);

CREATE TABLE IF NOT EXISTS purchase_contract_retention_releases (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    contract_id TEXT NOT NULL,
    release_date DATE NOT NULL,
    amount NUMERIC(18,2) NOT NULL,
    notes TEXT,
    invoice_id TEXT,
    status TEXT NOT NULL DEFAULT 'Released',
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    CONSTRAINT purchase_contract_retention_releases_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_contract_retention_releases_amount_check CHECK (amount > 0),
    CONSTRAINT purchase_contract_retention_releases_status_check CHECK (status IN ('Released', 'Cancelled'))
);

CREATE INDEX IF NOT EXISTS purchase_contract_retention_releases_contract_idx ON purchase_contract_retention_releases (contract_id);

CREATE TABLE IF NOT EXISTS purchase_contract_amendments (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    contract_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    reason TEXT NOT NULL,
    value_before NUMERIC(18,2),
    value_after NUMERIC(18,2),
    changes JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT purchase_contract_amendments_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS purchase_contract_amendments_contract_idx ON purchase_contract_amendments (contract_id, seq);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_settings_account_fkey') THEN
    ALTER TABLE purchase_contract_settings ADD CONSTRAINT purchase_contract_settings_account_fkey FOREIGN KEY (retention_account_id) REFERENCES accounts(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contracts_party_fkey') THEN
    ALTER TABLE purchase_contracts ADD CONSTRAINT purchase_contracts_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contracts_expense_fkey') THEN
    ALTER TABLE purchase_contracts ADD CONSTRAINT purchase_contracts_expense_fkey FOREIGN KEY (expense_account_id) REFERENCES accounts(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contracts_retention_fkey') THEN
    ALTER TABLE purchase_contracts ADD CONSTRAINT purchase_contracts_retention_fkey FOREIGN KEY (retention_account_id) REFERENCES accounts(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_lines_contract_fkey') THEN
    ALTER TABLE purchase_contract_lines ADD CONSTRAINT purchase_contract_lines_contract_fkey FOREIGN KEY (contract_id) REFERENCES purchase_contracts(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_lines_inv_fkey') THEN
    ALTER TABLE purchase_contract_lines ADD CONSTRAINT purchase_contract_lines_inv_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_lines_svc_fkey') THEN
    ALTER TABLE purchase_contract_lines ADD CONSTRAINT purchase_contract_lines_svc_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_lines_account_fkey') THEN
    ALTER TABLE purchase_contract_lines ADD CONSTRAINT purchase_contract_lines_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_order_items_contract_line_fkey') THEN
    ALTER TABLE purchase_order_items ADD CONSTRAINT purchase_order_items_contract_line_fkey FOREIGN KEY (contract_line_id) REFERENCES purchase_contract_lines(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_certificates_contract_fkey') THEN
    ALTER TABLE purchase_contract_certificates ADD CONSTRAINT purchase_contract_certificates_contract_fkey FOREIGN KEY (contract_id) REFERENCES purchase_contracts(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_certificates_invoice_fkey') THEN
    ALTER TABLE purchase_contract_certificates ADD CONSTRAINT purchase_contract_certificates_invoice_fkey FOREIGN KEY (invoice_id) REFERENCES purchase_invoices(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_certificate_lines_cert_fkey') THEN
    ALTER TABLE purchase_contract_certificate_lines ADD CONSTRAINT purchase_contract_certificate_lines_cert_fkey FOREIGN KEY (certificate_id) REFERENCES purchase_contract_certificates(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_certificate_lines_line_fkey') THEN
    ALTER TABLE purchase_contract_certificate_lines ADD CONSTRAINT purchase_contract_certificate_lines_line_fkey FOREIGN KEY (contract_line_id) REFERENCES purchase_contract_lines(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_retention_releases_contract_fkey') THEN
    ALTER TABLE purchase_contract_retention_releases ADD CONSTRAINT purchase_contract_retention_releases_contract_fkey FOREIGN KEY (contract_id) REFERENCES purchase_contracts(id) ON DELETE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_retention_releases_invoice_fkey') THEN
    ALTER TABLE purchase_contract_retention_releases ADD CONSTRAINT purchase_contract_retention_releases_invoice_fkey FOREIGN KEY (invoice_id) REFERENCES purchase_invoices(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contract_amendments_contract_fkey') THEN
    ALTER TABLE purchase_contract_amendments ADD CONSTRAINT purchase_contract_amendments_contract_fkey FOREIGN KEY (contract_id) REFERENCES purchase_contracts(id) ON DELETE CASCADE;
  END IF;
END $$;
