-- ─────────────────────────────────────────────────────────────────────
-- Grup diskon, rebate, dan komisi penjualan (padanan IFS "Customer Price Group / Sales Discount Group",
-- "Discount Agreement", "Rebate Agreement", dan "Commission Agreement").
--
--  * sales_customer_groups        : grup pelanggan (mis. Distributor, Retail). Pelanggan masuk grup lewat
--                                   party_sales_terms.customer_group_id (satu grup per pelanggan).
--  * sales_item_groups (+members) : grup barang/jasa penjualan (grup diskon); satu barang/jasa paling banyak satu grup.
--  * sales_discount_rules         : aturan diskon pelanggan / grup pelanggan / semua × barang / grup barang / semua, dengan
--                                   kuantitas minimum baris dan masa berlaku. Bila beberapa aturan cocok, dipakai yang paling
--                                   spesifik (pelanggan/barang tertentu > grup > semua; seri → pelanggan lebih dulu), lalu
--                                   kuantitas minimum terbesar, lalu diskon terbesar. Diskon aturan digabung dengan diskon
--                                   daftar harga: bertingkat (5% + 3% = 7,85%) atau dijumlah (8%) — discount_mode.
--  * sales_people                 : sales/agen; party_id = mitra penerima komisi (baris utang komisi memakai mitra ini).
--                                   Sales bawaan pelanggan di party_sales_terms.salesperson_id; sales per dokumen di
--                                   sales_orders.salesperson_id dan sales_invoices.salesperson_id.
--                                   Sales sebuah invoice = sales invoice → sales Sales Order asalnya → sales bawaan pelanggan.
--  * sales_incentive_settings     : cara gabung diskon, akun rebate, akun beban & utang komisi, dasar komisi
--                                   (Invoiced = invoice terbit, Paid = invoice sudah lunas saat dihitung).
--  * sales_rebate_agreements (+tiers): perjanjian rebate per pelanggan atau per grup pelanggan (tiap anggota dihitung
--                                   sendiri), cakupan barang, dasar nilai (DPP setelah diskon) atau kuantitas, tingkat
--                                   (Retro = seluruh volume memakai tarif tingkat yang tercapai; Progressive = tarif per
--                                   lapisan), masa berlaku. Retur dalam masa berlaku mengurangi volume.
--  * sales_rebate_settlements (+lines): penyelesaian rebate s.d. tanggal — kumulatif: hak rebate s.d. tanggal dikurangi rebate
--                                   yang sudah diselesaikan. Jurnal Rebate Penjualan (D) / Uang Muka Pelanggan (K, per
--                                   pelanggan) + kredit pelanggan (payment CustomerDeposit) yang bisa dipakai di invoice
--                                   berikutnya atau dikembalikan. Rebate tidak mengoreksi PPN keluaran.
--  * sales_commission_rules       : tarif komisi per sales (atau semua sales) × pelanggan/grup/semua × barang/grup/semua,
--                                   masa berlaku. Aturan khusus sales didahulukan atas aturan semua sales.
--  * sales_commission_runs (+lines): perhitungan komisi s.d. tanggal per baris invoice → jurnal Beban Komisi (D) /
--                                   Hutang Komisi (K, mitra sales). Tarif & sales baris invoice dikunci sejak pertama kali
--                                   dihitung; perhitungan berikutnya hanya mengoreksi retur dan invoice yang dibatalkan.
--
-- Akun dibuat bila nomornya belum ada: 4.5 Rebate Penjualan, 2.2.8 Hutang Komisi Penjualan.
-- Modul hak akses: Sales Order (sales_order); posting & pembatalan rebate/komisi serta pengaturan akun butuh kapabilitas
-- sales.incentive_post.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–25.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS sales_customer_groups (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    notes TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_customer_groups_pkey PRIMARY KEY (id),
    CONSTRAINT sales_customer_groups_code_key UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS sales_item_groups (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    notes TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_item_groups_pkey PRIMARY KEY (id),
    CONSTRAINT sales_item_groups_code_key UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS sales_item_group_members (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    group_id TEXT NOT NULL,
    inventory_item_id TEXT,
    service_item_id TEXT,
    CONSTRAINT sales_item_group_members_pkey PRIMARY KEY (id),
    CONSTRAINT sales_item_group_members_target_check CHECK ((inventory_item_id IS NOT NULL) <> (service_item_id IS NOT NULL)),
    CONSTRAINT sales_item_group_members_group_fkey FOREIGN KEY (group_id) REFERENCES sales_item_groups(id) ON DELETE CASCADE,
    CONSTRAINT sales_item_group_members_item_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE CASCADE,
    CONSTRAINT sales_item_group_members_service_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE CASCADE
);
-- Satu barang/jasa paling banyak satu grup.
CREATE UNIQUE INDEX IF NOT EXISTS sales_item_group_members_item_idx ON sales_item_group_members (inventory_item_id) WHERE inventory_item_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS sales_item_group_members_service_idx ON sales_item_group_members (service_item_id) WHERE service_item_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS sales_item_group_members_group_idx ON sales_item_group_members (group_id);

CREATE TABLE IF NOT EXISTS sales_people (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    user_id TEXT,
    party_id TEXT,
    phone TEXT,
    email TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_people_pkey PRIMARY KEY (id),
    CONSTRAINT sales_people_code_key UNIQUE (code),
    CONSTRAINT sales_people_user_fkey FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT sales_people_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE SET NULL
);

ALTER TABLE party_sales_terms ADD COLUMN IF NOT EXISTS customer_group_id TEXT;
ALTER TABLE party_sales_terms ADD COLUMN IF NOT EXISTS salesperson_id TEXT;
ALTER TABLE sales_orders ADD COLUMN IF NOT EXISTS salesperson_id TEXT;
ALTER TABLE sales_invoices ADD COLUMN IF NOT EXISTS salesperson_id TEXT;
CREATE INDEX IF NOT EXISTS party_sales_terms_customer_group_idx ON party_sales_terms (customer_group_id);
CREATE INDEX IF NOT EXISTS party_sales_terms_salesperson_idx ON party_sales_terms (salesperson_id);
CREATE INDEX IF NOT EXISTS sales_orders_salesperson_idx ON sales_orders (salesperson_id);
CREATE INDEX IF NOT EXISTS sales_invoices_salesperson_idx ON sales_invoices (salesperson_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_sales_terms_customer_group_fkey') THEN
    ALTER TABLE party_sales_terms ADD CONSTRAINT party_sales_terms_customer_group_fkey FOREIGN KEY (customer_group_id) REFERENCES sales_customer_groups(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_sales_terms_salesperson_fkey') THEN
    ALTER TABLE party_sales_terms ADD CONSTRAINT party_sales_terms_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_orders_salesperson_fkey') THEN
    ALTER TABLE sales_orders ADD CONSTRAINT sales_orders_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_invoices_salesperson_fkey') THEN
    ALTER TABLE sales_invoices ADD CONSTRAINT sales_invoices_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE SET NULL;
  END IF;
END $$;

CREATE TABLE IF NOT EXISTS sales_discount_rules (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    party_id TEXT,
    customer_group_id TEXT,
    item_group_id TEXT,
    inventory_item_id TEXT,
    service_item_id TEXT,
    min_qty NUMERIC(15,3) NOT NULL DEFAULT 0,
    discount_pct NUMERIC(5,2) NOT NULL,
    valid_from DATE,
    valid_to DATE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_discount_rules_pkey PRIMARY KEY (id),
    CONSTRAINT sales_discount_rules_code_key UNIQUE (code),
    CONSTRAINT sales_discount_rules_customer_check CHECK (party_id IS NULL OR customer_group_id IS NULL),
    CONSTRAINT sales_discount_rules_item_check CHECK (num_nonnulls(item_group_id, inventory_item_id, service_item_id) <= 1),
    CONSTRAINT sales_discount_rules_value_check CHECK (discount_pct > 0 AND discount_pct <= 100 AND min_qty >= 0),
    CONSTRAINT sales_discount_rules_dates_check CHECK (valid_from IS NULL OR valid_to IS NULL OR valid_to >= valid_from),
    CONSTRAINT sales_discount_rules_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE,
    CONSTRAINT sales_discount_rules_customer_group_fkey FOREIGN KEY (customer_group_id) REFERENCES sales_customer_groups(id) ON DELETE CASCADE,
    CONSTRAINT sales_discount_rules_item_group_fkey FOREIGN KEY (item_group_id) REFERENCES sales_item_groups(id) ON DELETE CASCADE,
    CONSTRAINT sales_discount_rules_item_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE CASCADE,
    CONSTRAINT sales_discount_rules_service_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS sales_discount_rules_party_idx ON sales_discount_rules (party_id);
CREATE INDEX IF NOT EXISTS sales_discount_rules_customer_group_idx ON sales_discount_rules (customer_group_id);
CREATE INDEX IF NOT EXISTS sales_discount_rules_item_group_idx ON sales_discount_rules (item_group_id);
CREATE INDEX IF NOT EXISTS sales_discount_rules_item_idx ON sales_discount_rules (inventory_item_id);
CREATE INDEX IF NOT EXISTS sales_discount_rules_service_idx ON sales_discount_rules (service_item_id);

-- Akun rebate & utang komisi (dibuat bila nomornya belum dipakai).
INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'Rebate Penjualan', '4.5', 'REVENUE', 'REVENUE', FALSE, TRUE, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = '4'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '4')
ON CONFLICT (account_number) DO NOTHING;
INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'Hutang Komisi Penjualan', '2.2.8', 'LIABILITY', 'LIABILITY', FALSE, TRUE, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = '2.2'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '2.2')
ON CONFLICT (account_number) DO NOTHING;

CREATE TABLE IF NOT EXISTS sales_incentive_settings (
    id TEXT NOT NULL DEFAULT 'default',
    discount_mode TEXT NOT NULL DEFAULT 'Cascade',
    commission_basis TEXT NOT NULL DEFAULT 'Invoiced',
    rebate_account_id TEXT,
    commission_expense_account_id TEXT,
    commission_payable_account_id TEXT,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_incentive_settings_pkey PRIMARY KEY (id),
    CONSTRAINT sales_incentive_settings_mode_check CHECK (discount_mode IN ('Cascade', 'Additive')),
    CONSTRAINT sales_incentive_settings_basis_check CHECK (commission_basis IN ('Invoiced', 'Paid')),
    CONSTRAINT sales_incentive_settings_rebate_fkey FOREIGN KEY (rebate_account_id) REFERENCES accounts(id) ON DELETE SET NULL,
    CONSTRAINT sales_incentive_settings_expense_fkey FOREIGN KEY (commission_expense_account_id) REFERENCES accounts(id) ON DELETE SET NULL,
    CONSTRAINT sales_incentive_settings_payable_fkey FOREIGN KEY (commission_payable_account_id) REFERENCES accounts(id) ON DELETE SET NULL
);

-- Akun bawaan hanya dipilih bila namanya sesuai (nomor yang sama bisa dipakai untuk akun lain di bagan akun perusahaan).
INSERT INTO sales_incentive_settings (id, rebate_account_id, commission_expense_account_id, commission_payable_account_id)
SELECT 'default',
       COALESCE((SELECT id FROM accounts WHERE account_number = '4.5' AND name ILIKE '%rebate%' AND NOT is_group),
                (SELECT a.id FROM system_account_mappings m JOIN accounts a ON a.id = m.account_id WHERE m.role = 'SALES_DISCOUNT'
                 ORDER BY m.sort_order LIMIT 1)),
       (SELECT id FROM accounts WHERE account_number = '6.2' AND name ILIKE '%komisi%' AND NOT is_group),
       (SELECT id FROM accounts WHERE account_number = '2.2.8' AND name ILIKE '%komisi%' AND NOT is_group)
WHERE NOT EXISTS (SELECT 1 FROM sales_incentive_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS sales_rebate_agreements (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    party_id TEXT,
    customer_group_id TEXT,
    item_group_id TEXT,
    inventory_item_id TEXT,
    service_item_id TEXT,
    basis TEXT NOT NULL DEFAULT 'Value',
    method TEXT NOT NULL DEFAULT 'Retro',
    valid_from DATE NOT NULL,
    valid_to DATE NOT NULL,
    account_id TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_rebate_agreements_pkey PRIMARY KEY (id),
    CONSTRAINT sales_rebate_agreements_code_key UNIQUE (code),
    CONSTRAINT sales_rebate_agreements_customer_check CHECK (num_nonnulls(party_id, customer_group_id) = 1),
    CONSTRAINT sales_rebate_agreements_item_check CHECK (num_nonnulls(item_group_id, inventory_item_id, service_item_id) <= 1),
    CONSTRAINT sales_rebate_agreements_basis_check CHECK (basis IN ('Value', 'Quantity')),
    CONSTRAINT sales_rebate_agreements_method_check CHECK (method IN ('Retro', 'Progressive')),
    CONSTRAINT sales_rebate_agreements_dates_check CHECK (valid_to >= valid_from),
    CONSTRAINT sales_rebate_agreements_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_agreements_customer_group_fkey FOREIGN KEY (customer_group_id) REFERENCES sales_customer_groups(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_agreements_item_group_fkey FOREIGN KEY (item_group_id) REFERENCES sales_item_groups(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_agreements_item_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_agreements_service_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_agreements_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS sales_rebate_agreements_party_idx ON sales_rebate_agreements (party_id);
CREATE INDEX IF NOT EXISTS sales_rebate_agreements_customer_group_idx ON sales_rebate_agreements (customer_group_id);

CREATE TABLE IF NOT EXISTS sales_rebate_tiers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    agreement_id TEXT NOT NULL,
    threshold NUMERIC(18,3) NOT NULL,
    rate_pct NUMERIC(5,2) NOT NULL,
    CONSTRAINT sales_rebate_tiers_pkey PRIMARY KEY (id),
    CONSTRAINT sales_rebate_tiers_key UNIQUE (agreement_id, threshold),
    CONSTRAINT sales_rebate_tiers_value_check CHECK (threshold >= 0 AND rate_pct > 0 AND rate_pct <= 100),
    CONSTRAINT sales_rebate_tiers_agreement_fkey FOREIGN KEY (agreement_id) REFERENCES sales_rebate_agreements(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS sales_rebate_settlements (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    settlement_number TEXT NOT NULL,
    agreement_id TEXT NOT NULL,
    date DATE NOT NULL,
    period_from DATE NOT NULL,
    period_to DATE NOT NULL,
    total_amount NUMERIC(15,2) NOT NULL,
    journal_entry_id TEXT,
    status TEXT NOT NULL DEFAULT 'Posted',
    notes TEXT,
    cancel_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    CONSTRAINT sales_rebate_settlements_pkey PRIMARY KEY (id),
    CONSTRAINT sales_rebate_settlements_number_key UNIQUE (settlement_number),
    CONSTRAINT sales_rebate_settlements_status_check CHECK (status IN ('Posted', 'Cancelled')),
    CONSTRAINT sales_rebate_settlements_agreement_fkey FOREIGN KEY (agreement_id) REFERENCES sales_rebate_agreements(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_settlements_journal_fkey FOREIGN KEY (journal_entry_id) REFERENCES journal_entries(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS sales_rebate_settlements_agreement_idx ON sales_rebate_settlements (agreement_id);

CREATE TABLE IF NOT EXISTS sales_rebate_settlement_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    settlement_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    basis_value NUMERIC(18,2) NOT NULL,
    basis_qty NUMERIC(18,3) NOT NULL,
    rate_pct NUMERIC(9,4) NOT NULL,
    earned NUMERIC(15,2) NOT NULL,
    previously_settled NUMERIC(15,2) NOT NULL,
    amount NUMERIC(15,2) NOT NULL,
    deposit_payment_id TEXT,
    CONSTRAINT sales_rebate_settlement_lines_pkey PRIMARY KEY (id),
    CONSTRAINT sales_rebate_settlement_lines_settlement_fkey FOREIGN KEY (settlement_id) REFERENCES sales_rebate_settlements(id) ON DELETE CASCADE,
    CONSTRAINT sales_rebate_settlement_lines_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT,
    CONSTRAINT sales_rebate_settlement_lines_deposit_fkey FOREIGN KEY (deposit_payment_id) REFERENCES payments(id) ON DELETE SET NULL
);
CREATE INDEX IF NOT EXISTS sales_rebate_settlement_lines_settlement_idx ON sales_rebate_settlement_lines (settlement_id);
CREATE INDEX IF NOT EXISTS sales_rebate_settlement_lines_party_idx ON sales_rebate_settlement_lines (party_id);

CREATE TABLE IF NOT EXISTS sales_commission_rules (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    salesperson_id TEXT,
    party_id TEXT,
    customer_group_id TEXT,
    item_group_id TEXT,
    inventory_item_id TEXT,
    service_item_id TEXT,
    rate_pct NUMERIC(5,2) NOT NULL,
    valid_from DATE,
    valid_to DATE,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_commission_rules_pkey PRIMARY KEY (id),
    CONSTRAINT sales_commission_rules_customer_check CHECK (party_id IS NULL OR customer_group_id IS NULL),
    CONSTRAINT sales_commission_rules_item_check CHECK (num_nonnulls(item_group_id, inventory_item_id, service_item_id) <= 1),
    CONSTRAINT sales_commission_rules_rate_check CHECK (rate_pct >= 0 AND rate_pct <= 100),
    CONSTRAINT sales_commission_rules_dates_check CHECK (valid_from IS NULL OR valid_to IS NULL OR valid_to >= valid_from),
    CONSTRAINT sales_commission_rules_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_rules_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_rules_customer_group_fkey FOREIGN KEY (customer_group_id) REFERENCES sales_customer_groups(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_rules_item_group_fkey FOREIGN KEY (item_group_id) REFERENCES sales_item_groups(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_rules_item_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_rules_service_fkey FOREIGN KEY (service_item_id) REFERENCES service_items(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS sales_commission_rules_salesperson_idx ON sales_commission_rules (salesperson_id);

CREATE TABLE IF NOT EXISTS sales_commission_runs (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    run_number TEXT NOT NULL,
    date DATE NOT NULL,
    basis TEXT NOT NULL,
    salesperson_id TEXT,
    total_amount NUMERIC(15,2) NOT NULL,
    journal_entry_id TEXT,
    status TEXT NOT NULL DEFAULT 'Posted',
    notes TEXT,
    cancel_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    CONSTRAINT sales_commission_runs_pkey PRIMARY KEY (id),
    CONSTRAINT sales_commission_runs_number_key UNIQUE (run_number),
    CONSTRAINT sales_commission_runs_basis_check CHECK (basis IN ('Invoiced', 'Paid')),
    CONSTRAINT sales_commission_runs_status_check CHECK (status IN ('Posted', 'Cancelled')),
    CONSTRAINT sales_commission_runs_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE RESTRICT,
    CONSTRAINT sales_commission_runs_journal_fkey FOREIGN KEY (journal_entry_id) REFERENCES journal_entries(id) ON DELETE SET NULL
);

CREATE TABLE IF NOT EXISTS sales_commission_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    run_id TEXT NOT NULL,
    salesperson_id TEXT NOT NULL,
    sales_invoice_id TEXT NOT NULL,
    sales_invoice_item_id TEXT NOT NULL,
    kind TEXT NOT NULL DEFAULT 'New',
    rule_id TEXT,
    rate_pct NUMERIC(5,2) NOT NULL,
    base_amount NUMERIC(15,2) NOT NULL,
    commission NUMERIC(15,2) NOT NULL,
    previous_amount NUMERIC(15,2) NOT NULL DEFAULT 0,
    amount NUMERIC(15,2) NOT NULL,
    CONSTRAINT sales_commission_lines_pkey PRIMARY KEY (id),
    CONSTRAINT sales_commission_lines_kind_check CHECK (kind IN ('New', 'Adjustment')),
    CONSTRAINT sales_commission_lines_run_fkey FOREIGN KEY (run_id) REFERENCES sales_commission_runs(id) ON DELETE CASCADE,
    CONSTRAINT sales_commission_lines_salesperson_fkey FOREIGN KEY (salesperson_id) REFERENCES sales_people(id) ON DELETE RESTRICT,
    CONSTRAINT sales_commission_lines_invoice_fkey FOREIGN KEY (sales_invoice_id) REFERENCES sales_invoices(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS sales_commission_lines_run_idx ON sales_commission_lines (run_id);
CREATE INDEX IF NOT EXISTS sales_commission_lines_invoice_idx ON sales_commission_lines (sales_invoice_id);
CREATE INDEX IF NOT EXISTS sales_commission_lines_item_idx ON sales_commission_lines (sales_invoice_item_id);

-- Sales sebuah invoice: sales di invoice → sales Sales Order asal (lewat baris SO langsung atau baris Surat Jalan) →
-- sales bawaan pelanggan.
CREATE OR REPLACE FUNCTION sales_invoice_salesperson(p_invoice TEXT) RETURNS TEXT AS $$
  SELECT COALESCE(
    (SELECT si.salesperson_id FROM sales_invoices si WHERE si.id = p_invoice),
    (SELECT so.salesperson_id FROM sales_invoice_items sii
       LEFT JOIN delivery_order_items doi ON doi.id = sii.delivery_order_item_id
       JOIN sales_order_items soi ON soi.id = COALESCE(sii.sales_order_item_id, doi.sales_order_item_id)
       JOIN sales_orders so ON so.id = soi.sales_order_id
     WHERE sii.sales_invoice_id = p_invoice AND so.salesperson_id IS NOT NULL
     ORDER BY so.date, so.so_number LIMIT 1),
    (SELECT t.salesperson_id FROM sales_invoices si JOIN party_sales_terms t ON t.party_id = si.party_id WHERE si.id = p_invoice)
  );
$$ LANGUAGE sql STABLE;
