-- ─────────────────────────────────────────────────────────────────────
-- Multi-mata uang (valas): kurs, dokumen valas, pelunasan dengan selisih kurs terealisasi, revaluasi akhir bulan.
--
--  * currencies        : mata uang (IDR = mata uang fungsional).
--  * exchange_rates    : kurs per mata uang per tanggal (Rupiah per 1 unit), sumber Manual / BI / KMK (kurs pajak).
--  * fx_documents      : invoice penjualan/pembelian yang bernilai valas: kurs invoice dan nilai valasnya. Nilai Rupiah
--                        invoice tetap dicatat seperti biasa (= valas × kurs invoice); sisa valas = sisa Rupiah / kurs invoice.
--  * fx_settlements    : pelunasan valas: pembayaran biasa senilai Rupiah kurs invoice (dialokasikan ke invoice itu) +
--                        jurnal selisih kurs terealisasi (kurs bayar − kurs invoice) ke akun Laba/Rugi Selisih Kurs.
--  * fx_revaluations   : revaluasi akhir bulan sisa dokumen valas ke kurs penutup → jurnal selisih kurs belum terealisasi
--                        (ke akun penyesuaian kurs piutang/hutang, bukan buku pembantu) + jurnal balik tanggal 1 bulan berikutnya.
--
-- Akun penyesuaian kurs dibuat bila belum ada: 1.2.9 Penyesuaian Kurs Piutang, 2.1.9 Penyesuaian Kurs Hutang.
-- Modul hak akses: Buku Besar / Jurnal (journal).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–18.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS currencies (
    code CHAR(3) NOT NULL,
    name TEXT NOT NULL,
    symbol TEXT,
    decimals INTEGER NOT NULL DEFAULT 2,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT currencies_pkey PRIMARY KEY (code),
    CONSTRAINT currencies_code_check CHECK (code ~ '^[A-Z]{3}$')
);

INSERT INTO currencies (code, name, symbol, decimals) VALUES
    ('IDR', 'Rupiah', 'Rp', 0), ('USD', 'Dolar Amerika Serikat', 'US$', 2), ('EUR', 'Euro', '€', 2), ('SGD', 'Dolar Singapura', 'S$', 2),
    ('JPY', 'Yen Jepang', '¥', 0), ('CNY', 'Yuan Tiongkok', 'CN¥', 2), ('AUD', 'Dolar Australia', 'A$', 2), ('MYR', 'Ringgit Malaysia', 'RM', 2)
ON CONFLICT (code) DO NOTHING;

CREATE TABLE IF NOT EXISTS exchange_rates (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    currency_code CHAR(3) NOT NULL,
    rate_date DATE NOT NULL,
    rate NUMERIC(18,6) NOT NULL,
    source TEXT NOT NULL DEFAULT 'Manual',
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT exchange_rates_pkey PRIMARY KEY (id),
    CONSTRAINT exchange_rates_key UNIQUE (currency_code, rate_date),
    CONSTRAINT exchange_rates_rate_check CHECK (rate > 0),
    CONSTRAINT exchange_rates_source_check CHECK (source IN ('Manual', 'BI', 'KMK'))
);

CREATE TABLE IF NOT EXISTS fx_documents (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    doc_type TEXT NOT NULL,
    doc_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    currency_code CHAR(3) NOT NULL,
    rate NUMERIC(18,6) NOT NULL,
    foreign_total NUMERIC(18,2) NOT NULL,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fx_documents_pkey PRIMARY KEY (id),
    CONSTRAINT fx_documents_doc_key UNIQUE (doc_type, doc_id),
    CONSTRAINT fx_documents_type_check CHECK (doc_type IN ('SalesInvoice', 'PurchaseInvoice')),
    CONSTRAINT fx_documents_rate_check CHECK (rate > 0 AND foreign_total > 0)
);

CREATE TABLE IF NOT EXISTS fx_settlements (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    fx_document_id TEXT NOT NULL,
    payment_id TEXT,
    date DATE NOT NULL,
    foreign_amount NUMERIC(18,2) NOT NULL,
    rate NUMERIC(18,6) NOT NULL,
    idr_at_document_rate NUMERIC(15,2) NOT NULL,
    idr_at_payment_rate NUMERIC(15,2) NOT NULL,
    fx_gain NUMERIC(15,2) NOT NULL,
    journal_entry_id TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fx_settlements_pkey PRIMARY KEY (id),
    CONSTRAINT fx_settlements_amount_check CHECK (foreign_amount > 0 AND rate > 0)
);

CREATE TABLE IF NOT EXISTS fx_revaluations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    period TEXT NOT NULL,
    rate_date DATE NOT NULL,
    total_gain NUMERIC(15,2) NOT NULL DEFAULT 0,
    total_loss NUMERIC(15,2) NOT NULL DEFAULT 0,
    journal_entry_id TEXT,
    reversal_journal_id TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fx_revaluations_pkey PRIMARY KEY (id),
    CONSTRAINT fx_revaluations_period_key UNIQUE (period),
    CONSTRAINT fx_revaluations_period_check CHECK (period ~ '^[0-9]{4}-(0[1-9]|1[0-2])$')
);

CREATE TABLE IF NOT EXISTS fx_revaluation_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    revaluation_id TEXT NOT NULL,
    fx_document_id TEXT NOT NULL,
    foreign_outstanding NUMERIC(18,2) NOT NULL,
    book_idr NUMERIC(15,2) NOT NULL,
    closing_rate NUMERIC(18,6) NOT NULL,
    revalued_idr NUMERIC(15,2) NOT NULL,
    gain NUMERIC(15,2) NOT NULL,
    CONSTRAINT fx_revaluation_lines_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS fx_settlements_doc_idx ON fx_settlements (fx_document_id);
CREATE INDEX IF NOT EXISTS fx_revaluation_lines_rev_idx ON fx_revaluation_lines (revaluation_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'exchange_rates_currency_fkey') THEN
    ALTER TABLE exchange_rates ADD CONSTRAINT exchange_rates_currency_fkey FOREIGN KEY (currency_code) REFERENCES currencies(code) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_documents_currency_fkey') THEN
    ALTER TABLE fx_documents ADD CONSTRAINT fx_documents_currency_fkey FOREIGN KEY (currency_code) REFERENCES currencies(code) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_documents_party_fkey') THEN
    ALTER TABLE fx_documents ADD CONSTRAINT fx_documents_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_settlements_doc_fkey') THEN
    ALTER TABLE fx_settlements ADD CONSTRAINT fx_settlements_doc_fkey FOREIGN KEY (fx_document_id) REFERENCES fx_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_settlements_payment_fkey') THEN
    ALTER TABLE fx_settlements ADD CONSTRAINT fx_settlements_payment_fkey FOREIGN KEY (payment_id) REFERENCES payments(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_revaluation_lines_rev_fkey') THEN
    ALTER TABLE fx_revaluation_lines ADD CONSTRAINT fx_revaluation_lines_rev_fkey FOREIGN KEY (revaluation_id) REFERENCES fx_revaluations(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'fx_revaluation_lines_doc_fkey') THEN
    ALTER TABLE fx_revaluation_lines ADD CONSTRAINT fx_revaluation_lines_doc_fkey FOREIGN KEY (fx_document_id) REFERENCES fx_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Akun penyesuaian kurs (kontra piutang/hutang) untuk revaluasi, agar buku pembantu piutang/hutang per pihak tidak berubah.
INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'Penyesuaian Kurs Piutang', '1.2.9', 'ASSET', 'ASSET', FALSE, TRUE, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = '1.2'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '1.2')
ON CONFLICT (account_number) DO NOTHING;
INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, created_at, updated_at)
SELECT gen_random_uuid()::text, 'Penyesuaian Kurs Hutang', '2.1.9', 'LIABILITY', 'LIABILITY', FALSE, TRUE, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = '2.1'), now(), now()
WHERE EXISTS (SELECT 1 FROM accounts WHERE account_number = '2.1')
ON CONFLICT (account_number) DO NOTHING;
