-- ─────────────────────────────────────────────────────────────────────
-- Usulan pembayaran massal ke pemasok (payment run) & file transfer bank.
--
--  * party_bank_accounts : rekening bank pihak (pemasok/pelanggan); satu rekening utama per pihak.
--  * payment_runs        : usulan pembayaran: tanggal bayar, akun kas/bank sumber, batas jatuh tempo; Draft → Approved
--                          (kapabilitas approval.decide, bukan pembuatnya) → Paid (pembayaran dibuat) | Cancelled.
--  * payment_run_lines   : per pemasok: nilai dibayar (≤ sisa tagihan saat diproses), snapshot rekening bank, dan
--                          pembayaran yang dibuat. Alokasi ke invoice mengikuti FIFO pembayaran biasa (invoice terlama dulu).
--
-- Modul hak akses: Transaksi Bank/Kas (payment).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–16.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS party_bank_accounts (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    party_id TEXT NOT NULL,
    bank_name TEXT NOT NULL,
    bank_code TEXT,
    account_number TEXT NOT NULL,
    account_name TEXT NOT NULL,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT party_bank_accounts_pkey PRIMARY KEY (id),
    CONSTRAINT party_bank_accounts_number_key UNIQUE (party_id, account_number)
);

CREATE UNIQUE INDEX IF NOT EXISTS party_bank_accounts_default_idx ON party_bank_accounts (party_id) WHERE is_default = TRUE;

CREATE TABLE IF NOT EXISTS payment_runs (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    run_number TEXT NOT NULL,
    payment_date DATE NOT NULL,
    due_until DATE NOT NULL,
    account_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Draft',
    notes TEXT,
    created_by_id TEXT NOT NULL,
    approved_by_id TEXT,
    approved_at TIMESTAMP(3),
    paid_by_id TEXT,
    paid_at TIMESTAMP(3),
    cancel_reason TEXT,
    cancelled_at TIMESTAMP(3),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT payment_runs_pkey PRIMARY KEY (id),
    CONSTRAINT payment_runs_number_key UNIQUE (run_number),
    CONSTRAINT payment_runs_status_check CHECK (status IN ('Draft', 'Approved', 'Paid', 'Cancelled'))
);

CREATE TABLE IF NOT EXISTS payment_run_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    run_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    amount NUMERIC(15,2) NOT NULL,
    bank_name TEXT,
    bank_code TEXT,
    bank_account_number TEXT,
    bank_account_name TEXT,
    payment_id TEXT,
    notes TEXT,
    CONSTRAINT payment_run_lines_pkey PRIMARY KEY (id),
    CONSTRAINT payment_run_lines_party_key UNIQUE (run_id, party_id),
    CONSTRAINT payment_run_lines_amount_check CHECK (amount > 0)
);

CREATE INDEX IF NOT EXISTS payment_run_lines_run_idx ON payment_run_lines (run_id);
CREATE INDEX IF NOT EXISTS payment_runs_status_idx ON payment_runs (status);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'party_bank_accounts_party_fkey') THEN
    ALTER TABLE party_bank_accounts ADD CONSTRAINT party_bank_accounts_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payment_runs_account_fkey') THEN
    ALTER TABLE payment_runs ADD CONSTRAINT payment_runs_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payment_run_lines_run_fkey') THEN
    ALTER TABLE payment_run_lines ADD CONSTRAINT payment_run_lines_run_fkey FOREIGN KEY (run_id) REFERENCES payment_runs(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payment_run_lines_party_fkey') THEN
    ALTER TABLE payment_run_lines ADD CONSTRAINT payment_run_lines_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'payment_run_lines_payment_fkey') THEN
    ALTER TABLE payment_run_lines ADD CONSTRAINT payment_run_lines_payment_fkey FOREIGN KEY (payment_id) REFERENCES payments(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;
