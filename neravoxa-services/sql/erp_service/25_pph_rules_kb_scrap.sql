-- ─────────────────────────────────────────────────────────────────────
-- Sisa kustomisasi KPI: PPh per pemasok × barang dan input scrap Kawasan Berikat.
--
--  * tax_party_item_pph : aturan PPh per pasangan pemasok × barang (padanan IFS "PPh Supplier for Purchase Part").
--                         pph_code_id NULL = pemasok itu tidak dipotong PPh untuk barang itu (mis. punya SKB).
--                         rate_override = tarif khusus (mis. tanpa NPWP); kosong = tarif jenis PPh.
--                         Penentuan PPh baris faktur pembelian: baris barang = pemasok × barang → barang
--                         (tax_item_profiles); baris tanpa barang (jasa) = default pemasok (party_tax_profiles).
--  * kb_scrap_entries   : dokumen scrap Kawasan Berikat (KBS-YYYYMM-NNNN).
--                         Generate = scrap timbul (dari produksi, barang rusak/reject, sisa proses) → gerakan masuk barang
--                         scrap, dan untuk barang rusak gerakan keluar barang asal.
--                         Dispose = pemusnahan/pengeluaran scrap → gerakan keluar barang scrap; ditautkan ke dokumen pabean
--                         (mis. BA Pemusnahan) lewat menu Dokumen pabean (jenis sumber KbScrap).
--  * kb_scrap_lines     : baris barang scrap (+ barang asal & jumlahnya untuk barang rusak) dan gerakan stok yang dibuat.
-- Gerakan stok memakai reference_type 'KbScrap' (tidak bisa dibatalkan per baris; batalkan dokumen scrapnya).
-- Modul hak akses: Pajak (tax) untuk aturan PPh, Kawasan Berikat (bonded_zone) untuk scrap.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–24.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS tax_party_item_pph (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    party_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    pph_code_id TEXT,
    rate_override NUMERIC(5,2),
    notes TEXT,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT tax_party_item_pph_pkey PRIMARY KEY (id),
    CONSTRAINT tax_party_item_pph_key UNIQUE (party_id, item_id),
    CONSTRAINT tax_party_item_pph_rate_check CHECK (rate_override IS NULL OR (rate_override >= 0 AND rate_override <= 100)),
    CONSTRAINT tax_party_item_pph_exempt_check CHECK (pph_code_id IS NOT NULL OR rate_override IS NULL),
    CONSTRAINT tax_party_item_pph_party_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE CASCADE,
    CONSTRAINT tax_party_item_pph_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE,
    CONSTRAINT tax_party_item_pph_code_fkey FOREIGN KEY (pph_code_id) REFERENCES tax_withholding_codes(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS tax_party_item_pph_item_idx ON tax_party_item_pph (item_id);

CREATE TABLE IF NOT EXISTS kb_scrap_entries (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    entry_number TEXT NOT NULL,
    kind TEXT NOT NULL,
    date DATE NOT NULL,
    warehouse_id TEXT NOT NULL,
    source TEXT NOT NULL,
    production_run_id TEXT,
    offset_account_id TEXT,
    status TEXT NOT NULL DEFAULT 'Posted',
    notes TEXT,
    cancel_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    cancelled_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    CONSTRAINT kb_scrap_entries_pkey PRIMARY KEY (id),
    CONSTRAINT kb_scrap_entries_number_key UNIQUE (entry_number),
    CONSTRAINT kb_scrap_entries_kind_check CHECK (kind IN ('Generate', 'Dispose')),
    CONSTRAINT kb_scrap_entries_source_check CHECK ((kind = 'Generate' AND source IN ('Production', 'Damaged', 'Process', 'Other'))
        OR (kind = 'Dispose' AND source IN ('Destruction', 'Other'))),
    CONSTRAINT kb_scrap_entries_status_check CHECK (status IN ('Posted', 'Cancelled')),
    CONSTRAINT kb_scrap_entries_warehouse_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id),
    CONSTRAINT kb_scrap_entries_run_fkey FOREIGN KEY (production_run_id) REFERENCES production_runs(id),
    CONSTRAINT kb_scrap_entries_account_fkey FOREIGN KEY (offset_account_id) REFERENCES accounts(id)
);
CREATE INDEX IF NOT EXISTS kb_scrap_entries_date_idx ON kb_scrap_entries (date);

CREATE TABLE IF NOT EXISTS kb_scrap_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    entry_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    scrap_item_id TEXT NOT NULL,
    quantity NUMERIC(18,3) NOT NULL,
    unit_value NUMERIC(18,2) NOT NULL DEFAULT 0,
    source_item_id TEXT,
    source_quantity NUMERIC(18,3),
    reason TEXT,
    scrap_movement_id TEXT,
    source_movement_id TEXT,
    CONSTRAINT kb_scrap_lines_pkey PRIMARY KEY (id),
    CONSTRAINT kb_scrap_lines_key UNIQUE (entry_id, line_no),
    CONSTRAINT kb_scrap_lines_qty_check CHECK (quantity > 0 AND unit_value >= 0),
    CONSTRAINT kb_scrap_lines_source_check CHECK ((source_item_id IS NULL AND source_quantity IS NULL)
        OR (source_item_id IS NOT NULL AND source_quantity > 0)),
    CONSTRAINT kb_scrap_lines_entry_fkey FOREIGN KEY (entry_id) REFERENCES kb_scrap_entries(id) ON DELETE CASCADE,
    CONSTRAINT kb_scrap_lines_item_fkey FOREIGN KEY (scrap_item_id) REFERENCES inventory_items(id),
    CONSTRAINT kb_scrap_lines_source_item_fkey FOREIGN KEY (source_item_id) REFERENCES inventory_items(id)
);
CREATE INDEX IF NOT EXISTS kb_scrap_lines_item_idx ON kb_scrap_lines (scrap_item_id);
