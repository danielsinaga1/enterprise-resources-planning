-- ─────────────────────────────────────────────────────────────────────
-- Kawasan Berikat (KB) — IT Inventory untuk pengawasan Bea Cukai.
--
--  * kb_settings          : profil penyelenggara KB (nomor & tanggal izin, kantor pabean pengawas, tanggal mulai
--                           pencatatan, apakah semua gudang termasuk gudang berikat).
--  * kb_warehouses        : daftar gudang berikat (dipakai bila kb_settings.all_warehouses_bonded = FALSE).
--  * kb_document_types    : jenis dokumen pabean (BC 2.3, BC 2.5, BC 2.6.1/2.6.2, BC 2.7, BC 3.0, BC 4.0/4.1, BA Pemusnahan).
--  * kb_item_profiles     : kelompok barang KB per item persediaan (bahan baku/penolong, barang jadi, sisa & scrap,
--                           mesin, peralatan) + pos tarif (HS). Item tanpa profil tidak masuk laporan KB.
--  * kb_documents         : dokumen pabean (jenis, nomor/tanggal pendaftaran, nomor aju, pengirim/penerima, valuta, nilai).
--  * kb_document_links    : tautan dokumen pabean → dokumen gerakan barang (STT, Surat Jalan, gerakan stok manual).
--                           Baris barang TIDAK disalin: dihitung langsung dari stock_movements dokumen tertaut.
--
-- Laporan mutasi (saldo awal, pemasukan, pengeluaran, penyesuaian, saldo akhir, stock opname, selisih) dihitung dari
-- ledger stock_movements item ber-profil KB di gudang berikat.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–07.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS kb_settings (
    id TEXT NOT NULL DEFAULT 'default',
    is_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    operator_name TEXT,
    license_number TEXT,
    license_date DATE,
    customs_office TEXT,
    -- pemeriksaan kelengkapan dokumen pabean dimulai dari tanggal ini
    start_date DATE,
    all_warehouses_bonded BOOLEAN NOT NULL DEFAULT TRUE,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_settings_pkey PRIMARY KEY (id)
);

INSERT INTO kb_settings (id, operator_name)
SELECT 'default', (SELECT c.company_name FROM company_settings c WHERE c.slug = 'default')
WHERE NOT EXISTS (SELECT 1 FROM kb_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS kb_warehouses (
    warehouse_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_warehouses_pkey PRIMARY KEY (warehouse_id)
);

CREATE TABLE IF NOT EXISTS kb_document_types (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    -- direction: In (pemasukan) | Out (pengeluaran)
    direction TEXT NOT NULL,
    name TEXT NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    sort_order INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_document_types_pkey PRIMARY KEY (id),
    CONSTRAINT kb_document_types_code_direction_key UNIQUE (code, direction)
);

CREATE TABLE IF NOT EXISTS kb_item_profiles (
    item_id TEXT NOT NULL,
    -- category: BahanBaku | BahanPenolong | BarangJadi | BarangSisa | Mesin | Peralatan
    category TEXT NOT NULL,
    hs_code TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_item_profiles_pkey PRIMARY KEY (item_id)
);

CREATE TABLE IF NOT EXISTS kb_documents (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    direction TEXT NOT NULL,
    doc_type_id TEXT NOT NULL,
    aju_number TEXT,
    registration_number TEXT NOT NULL,
    registration_date DATE NOT NULL,
    party_id TEXT,
    -- nama pengirim/penerima bila bukan mitra terdaftar (mis. pemasok luar negeri)
    party_name TEXT,
    -- kode negara asal (pemasukan) / tujuan (pengeluaran), ISO 3166 alpha-2
    country_code TEXT,
    currency TEXT NOT NULL DEFAULT 'IDR',
    exchange_rate NUMERIC(18,4) NOT NULL DEFAULT 1,
    -- nilai pabean total (CIF untuk pemasukan, FOB/nilai transaksi untuk pengeluaran) dalam valuta dokumen
    customs_value NUMERIC(18,2),
    -- status: Active | Cancelled
    status TEXT NOT NULL DEFAULT 'Active',
    cancelled_at TIMESTAMP(3),
    cancel_reason TEXT,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_documents_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS kb_document_links (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    kb_document_id TEXT NOT NULL,
    -- source_type: GoodsReceipt | DeliveryOrder | StockMovement (gerakan manual)
    source_type TEXT NOT NULL,
    source_id TEXT NOT NULL,
    source_number TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kb_document_links_pkey PRIMARY KEY (id),
    CONSTRAINT kb_document_links_doc_source_key UNIQUE (kb_document_id, source_type, source_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS kb_documents_active_registration_key
    ON kb_documents (doc_type_id, registration_number, registration_date) WHERE status = 'Active';
CREATE INDEX IF NOT EXISTS kb_documents_registration_date_idx ON kb_documents (registration_date);
CREATE INDEX IF NOT EXISTS kb_documents_direction_idx ON kb_documents (direction, status);
CREATE INDEX IF NOT EXISTS kb_document_links_source_idx ON kb_document_links (source_type, source_id);
CREATE INDEX IF NOT EXISTS kb_document_links_kb_document_id_idx ON kb_document_links (kb_document_id);
CREATE INDEX IF NOT EXISTS kb_item_profiles_category_idx ON kb_item_profiles (category);
-- Penelusuran gerakan per dokumen sumber (baris dokumen pabean, pemeriksaan kelengkapan).
CREATE INDEX IF NOT EXISTS stock_movements_reference_idx ON stock_movements (reference_type, reference_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kb_warehouses_warehouse_id_fkey') THEN
    ALTER TABLE kb_warehouses ADD CONSTRAINT kb_warehouses_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kb_item_profiles_item_id_fkey') THEN
    ALTER TABLE kb_item_profiles ADD CONSTRAINT kb_item_profiles_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kb_documents_doc_type_id_fkey') THEN
    ALTER TABLE kb_documents ADD CONSTRAINT kb_documents_doc_type_id_fkey FOREIGN KEY (doc_type_id) REFERENCES kb_document_types(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kb_documents_party_id_fkey') THEN
    ALTER TABLE kb_documents ADD CONSTRAINT kb_documents_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kb_document_links_kb_document_id_fkey') THEN
    ALTER TABLE kb_document_links ADD CONSTRAINT kb_document_links_kb_document_id_fkey FOREIGN KEY (kb_document_id) REFERENCES kb_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Jenis dokumen pabean bawaan (bisa dinonaktifkan atau ditambah di menu Kawasan Berikat → Master).
INSERT INTO kb_document_types (id, code, direction, name, sort_order)
SELECT gen_random_uuid()::text, v.code, v.direction, v.name, v.sort_order
FROM (VALUES
    ('BC 2.3',   'In',  'Impor barang untuk ditimbun di Kawasan Berikat', 10),
    ('BC 4.0',   'In',  'Pemasukan barang asal tempat lain dalam daerah pabean (lokal)', 20),
    ('BC 2.7',   'In',  'Pemasukan barang dari TPB/Kawasan Berikat lain', 30),
    ('BC 2.6.2', 'In',  'Pemasukan kembali barang yang dikeluarkan dengan jaminan (subkontrak/perbaikan)', 40),
    ('BC 3.0',   'Out', 'Ekspor (Pemberitahuan Ekspor Barang)', 110),
    ('BC 2.5',   'Out', 'Pengeluaran barang dari Kawasan Berikat untuk diimpor dipakai (lokal)', 120),
    ('BC 2.7',   'Out', 'Pengeluaran barang ke TPB/Kawasan Berikat lain', 130),
    ('BC 2.6.1', 'Out', 'Pengeluaran barang dengan jaminan (subkontrak/perbaikan)', 140),
    ('BC 4.1',   'Out', 'Pengeluaran kembali barang asal tempat lain dalam daerah pabean', 150),
    ('BA Pemusnahan', 'Out', 'Berita acara pemusnahan barang sisa/scrap/rusak', 160)
) AS v(code, direction, name, sort_order)
WHERE NOT EXISTS (SELECT 1 FROM kb_document_types)
ON CONFLICT (code, direction) DO NOTHING;

-- Modul RBAC baru "bonded_zone": sekali saja, salin hak modul Stok & Gudang ke role yang sudah ada.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'bonded_zone', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'inventory'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'bonded_zone')
ON CONFLICT (role_id, module) DO NOTHING;
