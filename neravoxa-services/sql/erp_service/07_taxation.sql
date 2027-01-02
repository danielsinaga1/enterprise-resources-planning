-- ─────────────────────────────────────────────────────────────────────
-- Pajak Indonesia (PPN & PPh) — administrasi faktur pajak dan bukti potong untuk PKP.
--
--  * tax_company_profile      : profil pajak perusahaan (PKP, NPWP 16 digit, NITKU, tarif PPN, mode posting pembelian).
--  * party_tax_profiles       : identitas pajak mitra (jenis ID, NIK/paspor, NITKU, nama & alamat pajak, kode transaksi,
--                               jenis PPh default pemasok). NPWP tetap di parties.tax_id.
--  * tax_withholding_codes    : jenis PPh / kode objek pajak (tarif, akun hutang PPh).
--  * tax_unit_codes           : pemetaan satuan ERP → kode satuan Coretax (UM.xxxx).
--  * tax_item_profiles        : kode barang/jasa Coretax, kode satuan, dan jenis PPh default per item.
--  * tax_invoices_out(_items) : Faktur Pajak Keluaran per invoice penjualan (Draft → Exported → Approved | Cancelled).
--  * tax_invoices_in          : Faktur Pajak Masukan per invoice pembelian (Pending | Credited | NotCredited).
--  * tax_withholdings         : bukti potong PPh — Out = kita memotong pemasok, In = kita dipotong pelanggan.
--  * tax_export_batches       : riwayat berkas XML impor Coretax.
--  * vat_settlements          : penyelesaian PPN per masa (jurnal PPN Keluaran vs Masukan → Kurang/Lebih Bayar).
--  * akun 2.2.7 PPN Kurang/(Lebih) Bayar; peran akun WHT_PAYABLE & VAT_SETTLEMENT; modul RBAC "tax".
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–06.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS tax_company_profile (
    id TEXT NOT NULL DEFAULT 'default',
    is_pkp BOOLEAN NOT NULL DEFAULT FALSE,
    npwp TEXT,
    nitku TEXT,
    tax_name TEXT,
    tax_address TEXT,
    -- tarif PPN undang-undang (12). Baris invoice bertarif lebih rendah (11) diekspor sebagai DPP Nilai Lain.
    vat_rate NUMERIC(5,2) NOT NULL DEFAULT 12,
    -- TRUE: invoice pembelian membukukan PPN Masukan & Hutang PPh terpisah (tidak dilebur ke harga pokok).
    separate_purchase_tax BOOLEAN NOT NULL DEFAULT FALSE,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_company_profile_pkey PRIMARY KEY (id)
);

INSERT INTO tax_company_profile (id, npwp, tax_name, tax_address)
SELECT 'default',
       (SELECT NULLIF(regexp_replace(COALESCE(c.tax_id, ''), '[^0-9]', '', 'g'), '') FROM company_settings c WHERE c.slug = 'default'),
       (SELECT c.company_name FROM company_settings c WHERE c.slug = 'default'),
       (SELECT c.address FROM company_settings c WHERE c.slug = 'default')
WHERE NOT EXISTS (SELECT 1 FROM tax_company_profile WHERE id = 'default');

CREATE TABLE IF NOT EXISTS tax_withholding_codes (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    -- pasal: PPh21 | PPh22 | PPh23 | PPh26 | PPh4(2) | PPh15
    article TEXT NOT NULL DEFAULT 'PPh23',
    rate NUMERIC(5,2) NOT NULL DEFAULT 0,
    payable_account_id TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_withholding_codes_pkey PRIMARY KEY (id),
    CONSTRAINT tax_withholding_codes_code_key UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS party_tax_profiles (
    party_id TEXT NOT NULL,
    -- jenis identitas pembeli di Coretax: TIN | National ID | Passport | Other ID
    id_type TEXT NOT NULL DEFAULT 'TIN',
    id_number TEXT,
    nitku TEXT,
    tax_name TEXT,
    tax_address TEXT,
    country TEXT NOT NULL DEFAULT 'IDN',
    email TEXT,
    -- kode transaksi faktur default (01–10); kosong = otomatis
    trx_code TEXT,
    pph_code_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT party_tax_profiles_pkey PRIMARY KEY (party_id)
);

CREATE TABLE IF NOT EXISTS tax_unit_codes (
    unit_key TEXT NOT NULL,
    unit_code TEXT NOT NULL,
    CONSTRAINT tax_unit_codes_pkey PRIMARY KEY (unit_key)
);

CREATE TABLE IF NOT EXISTS tax_item_profiles (
    -- ref_type: inventory | service
    ref_type TEXT NOT NULL,
    ref_id TEXT NOT NULL,
    goods_code TEXT,
    unit_code TEXT,
    pph_code_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_item_profiles_pkey PRIMARY KEY (ref_type, ref_id)
);

CREATE TABLE IF NOT EXISTS tax_export_batches (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    -- kind: FakturKeluaran | BuktiPotong
    kind TEXT NOT NULL,
    file_name TEXT NOT NULL,
    doc_count INTEGER NOT NULL DEFAULT 0,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_export_batches_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS tax_invoices_out (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    sales_invoice_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    faktur_date DATE NOT NULL,
    trx_code TEXT NOT NULL DEFAULT '04',
    add_info TEXT,
    facility_stamp TEXT,
    custom_doc TEXT,
    custom_doc_month_year TEXT,
    ref_desc TEXT,
    seller_idtku TEXT,
    buyer_tin TEXT,
    buyer_doc_type TEXT NOT NULL DEFAULT 'TIN',
    buyer_doc_number TEXT,
    buyer_country TEXT NOT NULL DEFAULT 'IDN',
    buyer_name TEXT NOT NULL,
    buyer_address TEXT,
    buyer_email TEXT,
    buyer_idtku TEXT,
    dpp NUMERIC(15,2) NOT NULL DEFAULT 0,
    other_tax_base NUMERIC(15,2) NOT NULL DEFAULT 0,
    vat NUMERIC(15,2) NOT NULL DEFAULT 0,
    -- status: Draft | Exported | Approved | Cancelled
    status TEXT NOT NULL DEFAULT 'Draft',
    -- nomor seri faktur pajak dari Coretax (diisi setelah faktur disetujui DJP)
    faktur_number TEXT,
    approved_at TIMESTAMP(3),
    export_batch_id TEXT,
    exported_at TIMESTAMP(3),
    cancelled_at TIMESTAMP(3),
    cancel_reason TEXT,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_invoices_out_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS tax_invoice_out_items (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    tax_invoice_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    -- opt: A = barang, B = jasa
    opt TEXT NOT NULL DEFAULT 'A',
    code TEXT NOT NULL DEFAULT '000000',
    name TEXT NOT NULL,
    unit_code TEXT NOT NULL DEFAULT 'UM.0033',
    price NUMERIC(15,2) NOT NULL DEFAULT 0,
    qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    total_discount NUMERIC(15,2) NOT NULL DEFAULT 0,
    tax_base NUMERIC(15,2) NOT NULL DEFAULT 0,
    other_tax_base NUMERIC(15,2) NOT NULL DEFAULT 0,
    vat_rate NUMERIC(5,2) NOT NULL DEFAULT 12,
    vat NUMERIC(15,2) NOT NULL DEFAULT 0,
    stlg_rate NUMERIC(5,2) NOT NULL DEFAULT 0,
    stlg NUMERIC(15,2) NOT NULL DEFAULT 0,
    CONSTRAINT tax_invoice_out_items_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS tax_invoices_in (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    purchase_invoice_id TEXT,
    party_id TEXT NOT NULL,
    seller_tin TEXT,
    seller_name TEXT NOT NULL,
    faktur_number TEXT NOT NULL,
    faktur_date DATE NOT NULL,
    dpp NUMERIC(15,2) NOT NULL DEFAULT 0,
    vat NUMERIC(15,2) NOT NULL DEFAULT 0,
    -- credit_status: Pending | Credited | NotCredited
    credit_status TEXT NOT NULL DEFAULT 'Pending',
    -- masa pajak pengkreditan (YYYY-MM)
    credit_period TEXT,
    is_cancelled BOOLEAN NOT NULL DEFAULT FALSE,
    cancelled_at TIMESTAMP(3),
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_invoices_in_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS tax_withholdings (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    -- direction: Out = kita memotong PPh pemasok (hutang PPh); In = pelanggan memotong PPh kita (kredit pajak)
    direction TEXT NOT NULL,
    -- source_type: PurchaseInvoice | SalesInvoice | Manual
    source_type TEXT NOT NULL DEFAULT 'Manual',
    source_id TEXT,
    party_id TEXT NOT NULL,
    code_id TEXT,
    tax_object_code TEXT,
    article TEXT NOT NULL DEFAULT 'PPh23',
    doc_date DATE NOT NULL,
    withholding_date DATE NOT NULL,
    period TEXT NOT NULL,
    tax_base NUMERIC(15,2) NOT NULL DEFAULT 0,
    rate NUMERIC(5,2) NOT NULL DEFAULT 0,
    amount NUMERIC(15,2) NOT NULL DEFAULT 0,
    -- jenis dokumen dasar pemotongan di Coretax: TaxInvoice | Invoice | Contract | PaymentProof | StatementLetter | Others
    document_type TEXT NOT NULL DEFAULT 'Invoice',
    document_number TEXT,
    -- nomor bukti potong (dari Coretax untuk Out; dari pelanggan untuk In)
    slip_number TEXT,
    -- status Out: Draft | Exported | Issued | Cancelled; In: Pending | Received | Cancelled
    status TEXT NOT NULL DEFAULT 'Draft',
    export_batch_id TEXT,
    exported_at TIMESTAMP(3),
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_withholdings_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS vat_settlements (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    period TEXT NOT NULL,
    output_vat NUMERIC(15,2) NOT NULL DEFAULT 0,
    input_vat NUMERIC(15,2) NOT NULL DEFAULT 0,
    -- net = output − input (positif = kurang bayar, negatif = lebih bayar)
    net NUMERIC(15,2) NOT NULL DEFAULT 0,
    -- saldo lebih bayar (debit akun PPN Kurang/Lebih Bayar) sebelum masa ini diposting
    carried_overpayment NUMERIC(15,2) NOT NULL DEFAULT 0,
    payable NUMERIC(15,2) NOT NULL DEFAULT 0,
    journal_number TEXT,
    journal_date DATE NOT NULL,
    -- status: Posted | Cancelled
    status TEXT NOT NULL DEFAULT 'Posted',
    notes TEXT,
    posted_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT vat_settlements_pkey PRIMARY KEY (id)
);

-- Satu faktur keluaran aktif per invoice; nomor faktur masukan aktif unik; satu penyelesaian aktif per masa.
CREATE UNIQUE INDEX IF NOT EXISTS tax_invoices_out_active_invoice_key ON tax_invoices_out (sales_invoice_id) WHERE status <> 'Cancelled';
CREATE UNIQUE INDEX IF NOT EXISTS tax_invoices_in_active_number_key ON tax_invoices_in (faktur_number) WHERE is_cancelled = FALSE;
CREATE UNIQUE INDEX IF NOT EXISTS vat_settlements_active_period_key ON vat_settlements (period) WHERE status = 'Posted';
CREATE INDEX IF NOT EXISTS tax_invoices_out_party_id_idx ON tax_invoices_out (party_id);
CREATE INDEX IF NOT EXISTS tax_invoices_out_status_idx ON tax_invoices_out (status);
CREATE INDEX IF NOT EXISTS tax_invoices_out_faktur_date_idx ON tax_invoices_out (faktur_date);
CREATE INDEX IF NOT EXISTS tax_invoice_out_items_tax_invoice_id_idx ON tax_invoice_out_items (tax_invoice_id);
CREATE INDEX IF NOT EXISTS tax_invoices_in_purchase_invoice_id_idx ON tax_invoices_in (purchase_invoice_id);
CREATE INDEX IF NOT EXISTS tax_invoices_in_party_id_idx ON tax_invoices_in (party_id);
CREATE INDEX IF NOT EXISTS tax_invoices_in_credit_period_idx ON tax_invoices_in (credit_period);
CREATE INDEX IF NOT EXISTS tax_withholdings_source_idx ON tax_withholdings (source_type, source_id);
CREATE INDEX IF NOT EXISTS tax_withholdings_party_id_idx ON tax_withholdings (party_id);
CREATE INDEX IF NOT EXISTS tax_withholdings_period_idx ON tax_withholdings (direction, period);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_tax_profiles_party_id_fkey') THEN
    ALTER TABLE party_tax_profiles ADD CONSTRAINT party_tax_profiles_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_tax_profiles_pph_code_id_fkey') THEN
    ALTER TABLE party_tax_profiles ADD CONSTRAINT party_tax_profiles_pph_code_id_fkey FOREIGN KEY (pph_code_id) REFERENCES tax_withholding_codes(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_item_profiles_pph_code_id_fkey') THEN
    ALTER TABLE tax_item_profiles ADD CONSTRAINT tax_item_profiles_pph_code_id_fkey FOREIGN KEY (pph_code_id) REFERENCES tax_withholding_codes(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_withholding_codes_payable_account_id_fkey') THEN
    ALTER TABLE tax_withholding_codes ADD CONSTRAINT tax_withholding_codes_payable_account_id_fkey FOREIGN KEY (payable_account_id) REFERENCES accounts(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_invoices_out_sales_invoice_id_fkey') THEN
    ALTER TABLE tax_invoices_out ADD CONSTRAINT tax_invoices_out_sales_invoice_id_fkey FOREIGN KEY (sales_invoice_id) REFERENCES sales_invoices(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_invoices_out_party_id_fkey') THEN
    ALTER TABLE tax_invoices_out ADD CONSTRAINT tax_invoices_out_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_invoice_out_items_tax_invoice_id_fkey') THEN
    ALTER TABLE tax_invoice_out_items ADD CONSTRAINT tax_invoice_out_items_tax_invoice_id_fkey FOREIGN KEY (tax_invoice_id) REFERENCES tax_invoices_out(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_invoices_in_purchase_invoice_id_fkey') THEN
    ALTER TABLE tax_invoices_in ADD CONSTRAINT tax_invoices_in_purchase_invoice_id_fkey FOREIGN KEY (purchase_invoice_id) REFERENCES purchase_invoices(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_invoices_in_party_id_fkey') THEN
    ALTER TABLE tax_invoices_in ADD CONSTRAINT tax_invoices_in_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_withholdings_party_id_fkey') THEN
    ALTER TABLE tax_withholdings ADD CONSTRAINT tax_withholdings_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'tax_withholdings_code_id_fkey') THEN
    ALTER TABLE tax_withholdings ADD CONSTRAINT tax_withholdings_code_id_fkey FOREIGN KEY (code_id) REFERENCES tax_withholding_codes(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;

-- Akun penyelesaian PPN: saldo kredit = PPN kurang bayar (hutang ke negara), saldo debit = lebih bayar (dikompensasi).
INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'PPN Kurang/(Lebih) Bayar', '2.2.7', 'LIABILITY', 'LIABILITY', FALSE, TRUE, 0, 'IDR',
       (SELECT id FROM accounts WHERE account_number = '2.2'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '2.2')
ON CONFLICT (account_number) DO NOTHING;

-- Peran akun sistem baru (hanya bila belum dipetakan).
INSERT INTO system_account_mappings (id, role, account_id, sort_order, created_at, updated_at)
SELECT gen_random_uuid()::text, 'WHT_PAYABLE', a.id, 0, now(), now() FROM accounts a
WHERE a.account_number = '2.2.2' AND NOT EXISTS (SELECT 1 FROM system_account_mappings m WHERE m.role = 'WHT_PAYABLE')
ON CONFLICT (role, account_id) DO NOTHING;
INSERT INTO system_account_mappings (id, role, account_id, sort_order, created_at, updated_at)
SELECT gen_random_uuid()::text, 'VAT_SETTLEMENT', a.id, 0, now(), now() FROM accounts a
WHERE a.account_number = '2.2.7' AND NOT EXISTS (SELECT 1 FROM system_account_mappings m WHERE m.role = 'VAT_SETTLEMENT')
ON CONFLICT (role, account_id) DO NOTHING;

-- Kode satuan Coretax untuk satuan yang umum dipakai (kunci = satuan huruf kecil). Satuan lain → UM.0033 (Lainnya).
INSERT INTO tax_unit_codes (unit_key, unit_code) VALUES
    ('ton', 'UM.0001'), ('mt', 'UM.0001'), ('kg', 'UM.0003'), ('kilogram', 'UM.0003'), ('gram', 'UM.0004'), ('gr', 'UM.0004'),
    ('kl', 'UM.0006'), ('kiloliter', 'UM.0006'), ('liter', 'UM.0007'), ('ltr', 'UM.0007'), ('l', 'UM.0007'),
    ('m', 'UM.0013'), ('meter', 'UM.0013'), ('m2', 'UM.0012'), ('cm', 'UM.0015'), ('lusin', 'UM.0017'),
    ('unit', 'UM.0018'), ('set', 'UM.0019'), ('lembar', 'UM.0020'), ('lbr', 'UM.0020'),
    ('pcs', 'UM.0021'), ('pc', 'UM.0021'), ('buah', 'UM.0021'), ('box', 'UM.0022'), ('boks', 'UM.0022'), ('dus', 'UM.0022'),
    ('karton', 'UM.0037'), ('drum', 'UM.0036'),
    ('tahun', 'UM.0023'), ('bulan', 'UM.0024'), ('minggu', 'UM.0025'), ('hari', 'UM.0026'), ('jam', 'UM.0027'),
    ('jasa', 'UM.0030'), ('kegiatan', 'UM.0030'), ('ls', 'UM.0030'), ('paket', 'UM.0030')
ON CONFLICT (unit_key) DO NOTHING;

-- Jenis PPh awal (kode objek pajak e-Bupot Unifikasi). Daftar bisa ditambah/diubah di menu Pajak → Master;
-- cocokkan kode dengan referensi Coretax sebelum dipakai mengekspor.
INSERT INTO tax_withholding_codes (id, code, name, article, rate, payable_account_id)
SELECT gen_random_uuid()::text, v.code, v.name, v.article, v.rate, (SELECT id FROM accounts WHERE account_number = v.acct)
FROM (VALUES
    ('24-104-01', 'Sewa dan penghasilan lain sehubungan penggunaan harta', 'PPh23', 2.00, '2.2.2'),
    ('24-104-02', 'Jasa teknik', 'PPh23', 2.00, '2.2.2'),
    ('24-104-03', 'Jasa manajemen', 'PPh23', 2.00, '2.2.2'),
    ('24-104-04', 'Jasa konsultan', 'PPh23', 2.00, '2.2.2'),
    ('28-403-02', 'Persewaan tanah dan/atau bangunan', 'PPh4(2)', 10.00, '2.2.4')
) AS v(code, name, article, rate, acct)
WHERE NOT EXISTS (SELECT 1 FROM tax_withholding_codes)
ON CONFLICT (code) DO NOTHING;

-- Modul RBAC baru "tax": sekali saja, salin hak modul Jurnal ke role yang sudah ada.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'tax', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'journal'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'tax')
ON CONFLICT (role_id, module) DO NOTHING;
