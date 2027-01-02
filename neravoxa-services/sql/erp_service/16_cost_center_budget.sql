-- ─────────────────────────────────────────────────────────────────────
-- Pusat biaya di buku besar & anggaran.
--
--  * Pusat biaya memakai master yang sudah ada: ga_cost_centers (juga dipakai Aset & Pengajuan Pembayaran).
--  * journal_line_cost_centers : pusat biaya per baris jurnal (journal_entry_accounts) — dari aturan akun (otomatis),
--                                pilihan baris jurnal manual, atau penandaan massal. Berlaku untuk semua sumber posting.
--  * account_cost_center_rules : pusat biaya bawaan per akun pendapatan/beban; trigger trg_journal_line_cost_center
--                                menandai baris baru akun itu secara otomatis.
--  * budgets, budget_lines     : anggaran per tahun fiskal × akun pendapatan/beban × (opsional) pusat biaya × bulan
--                                (period 'YYYY-MM'); Draft → Approved (terkunci).
--
-- Realisasi = baris jurnal berstatus Submitted: beban = debit − kredit, pendapatan = kredit − debit.
-- Modul hak akses: Buku Besar / Jurnal (journal) untuk mengubah; laporan bisa dibaca dengan izin Laporan.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–15.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS journal_line_cost_centers (
    journal_entry_account_id TEXT NOT NULL,
    cost_center_id TEXT NOT NULL,
    source TEXT NOT NULL DEFAULT 'Manual',
    assigned_by_id TEXT,
    assigned_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT journal_line_cost_centers_pkey PRIMARY KEY (journal_entry_account_id),
    CONSTRAINT journal_line_cost_centers_source_check CHECK (source IN ('Manual', 'Rule', 'Bulk'))
);

CREATE INDEX IF NOT EXISTS journal_line_cost_centers_cc_idx ON journal_line_cost_centers (cost_center_id);

CREATE TABLE IF NOT EXISTS account_cost_center_rules (
    account_id TEXT NOT NULL,
    cost_center_id TEXT NOT NULL,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT account_cost_center_rules_pkey PRIMARY KEY (account_id)
);

CREATE TABLE IF NOT EXISTS budgets (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fiscal_year_id TEXT NOT NULL,
    name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Draft',
    notes TEXT,
    created_by_id TEXT,
    approved_by_id TEXT,
    approved_at TIMESTAMP(3),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT budgets_pkey PRIMARY KEY (id),
    CONSTRAINT budgets_fy_name_key UNIQUE (fiscal_year_id, name),
    CONSTRAINT budgets_status_check CHECK (status IN ('Draft', 'Approved'))
);

CREATE TABLE IF NOT EXISTS budget_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    budget_id TEXT NOT NULL,
    account_id TEXT NOT NULL,
    cost_center_id TEXT,
    period TEXT NOT NULL,
    amount NUMERIC(15,2) NOT NULL,
    CONSTRAINT budget_lines_pkey PRIMARY KEY (id),
    CONSTRAINT budget_lines_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$')
);

CREATE UNIQUE INDEX IF NOT EXISTS budget_lines_key_idx ON budget_lines (budget_id, account_id, COALESCE(cost_center_id, ''), period);
CREATE INDEX IF NOT EXISTS budget_lines_budget_idx ON budget_lines (budget_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'journal_line_cost_centers_line_fkey') THEN
    ALTER TABLE journal_line_cost_centers ADD CONSTRAINT journal_line_cost_centers_line_fkey FOREIGN KEY (journal_entry_account_id) REFERENCES journal_entry_accounts(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'journal_line_cost_centers_cc_fkey') THEN
    ALTER TABLE journal_line_cost_centers ADD CONSTRAINT journal_line_cost_centers_cc_fkey FOREIGN KEY (cost_center_id) REFERENCES ga_cost_centers(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'account_cost_center_rules_account_fkey') THEN
    ALTER TABLE account_cost_center_rules ADD CONSTRAINT account_cost_center_rules_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'account_cost_center_rules_cc_fkey') THEN
    ALTER TABLE account_cost_center_rules ADD CONSTRAINT account_cost_center_rules_cc_fkey FOREIGN KEY (cost_center_id) REFERENCES ga_cost_centers(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'budgets_fiscal_year_fkey') THEN
    ALTER TABLE budgets ADD CONSTRAINT budgets_fiscal_year_fkey FOREIGN KEY (fiscal_year_id) REFERENCES fiscal_years(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'budget_lines_budget_fkey') THEN
    ALTER TABLE budget_lines ADD CONSTRAINT budget_lines_budget_fkey FOREIGN KEY (budget_id) REFERENCES budgets(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'budget_lines_account_fkey') THEN
    ALTER TABLE budget_lines ADD CONSTRAINT budget_lines_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'budget_lines_cc_fkey') THEN
    ALTER TABLE budget_lines ADD CONSTRAINT budget_lines_cc_fkey FOREIGN KEY (cost_center_id) REFERENCES ga_cost_centers(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
END $$;

-- Baris jurnal baru untuk akun yang punya aturan pusat biaya → ditandai otomatis (bisa ditimpa pilihan manual).
CREATE OR REPLACE FUNCTION journal_line_cost_center_rule() RETURNS trigger AS $$
BEGIN
  INSERT INTO journal_line_cost_centers (journal_entry_account_id, cost_center_id, source, assigned_at)
  SELECT NEW.id, r.cost_center_id, 'Rule', (now() AT TIME ZONE 'UTC')
  FROM account_cost_center_rules r WHERE r.account_id = NEW.account_id
  ON CONFLICT (journal_entry_account_id) DO NOTHING;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_journal_line_cost_center ON journal_entry_accounts;
CREATE TRIGGER trg_journal_line_cost_center
AFTER INSERT ON journal_entry_accounts
FOR EACH ROW EXECUTE FUNCTION journal_line_cost_center_rule();
