-- ─────────────────────────────────────────────────────────────────────
-- Dokumen terkendali & revisi (padanan IFS "Document Management": revisi, siklus status, persetujuan, objek terkait).
--
--  * controlled_documents       : dokumen DOK-YYYYMM-NNNN (atau kode sendiri, unik) dengan jenis (SOP, instruksi kerja,
--                                 gambar teknik, spesifikasi, formulir, kebijakan, lainnya), pemilik, bagian, interval
--                                 tinjauan berkala, revisi berlaku (released_revision_id), status Active / Obsolete.
--  * document_revisions         : revisi A, B, C… (atau 0, 1, 2…): Draft → InReview → Approved → Released → Superseded;
--                                 Draft ditolak pemeriksa kembali ke Draft (putaran baru); dokumen usang menandai revisi
--                                 rilis terakhir Obsolete. Ringkasan perubahan wajib untuk revisi setelah yang pertama.
--  * document_revision_files    : berkas per revisi (PDF/gambar, disimpan ErpFileStorage "documents/").
--  * document_revision_reviews  : pemeriksa per putaran review; semua harus menyetujui; satu penolakan mengembalikan Draft.
--  * document_links             : objek terkait (barang, aset, proyek, kontrak pembelian, mitra) — "dipakai di".
--
-- Modul hak akses baru "document_control" (disalin sekali dari hak Dokumen Legal EAM). Merilis revisi dan menyatakan
-- dokumen usang butuh kapabilitas document.release.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–30.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS controlled_documents (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    doc_number TEXT NOT NULL,
    title TEXT NOT NULL,
    doc_class TEXT NOT NULL DEFAULT 'Other',
    owner_user_id TEXT,
    department TEXT,
    description TEXT,
    revision_scheme TEXT NOT NULL DEFAULT 'Letter',
    review_interval_months INT,
    status TEXT NOT NULL DEFAULT 'Active',
    released_revision_id TEXT,
    next_review_date DATE,
    last_reviewed_at TIMESTAMP(3),
    last_reviewed_by_id TEXT,
    obsoleted_at TIMESTAMP(3),
    obsoleted_by_id TEXT,
    obsolete_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT controlled_documents_pkey PRIMARY KEY (id),
    CONSTRAINT controlled_documents_number_key UNIQUE (doc_number),
    CONSTRAINT controlled_documents_class_check CHECK (doc_class IN ('SOP', 'WorkInstruction', 'Drawing', 'Specification', 'Form', 'Policy', 'Other')),
    CONSTRAINT controlled_documents_scheme_check CHECK (revision_scheme IN ('Letter', 'Number')),
    CONSTRAINT controlled_documents_status_check CHECK (status IN ('Active', 'Obsolete')),
    CONSTRAINT controlled_documents_interval_check CHECK (review_interval_months IS NULL OR (review_interval_months >= 1 AND review_interval_months <= 120))
);

CREATE INDEX IF NOT EXISTS controlled_documents_owner_idx ON controlled_documents (owner_user_id);

CREATE TABLE IF NOT EXISTS document_revisions (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    document_id TEXT NOT NULL,
    seq INT NOT NULL,
    revision TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Draft',
    change_summary TEXT,
    review_round INT NOT NULL DEFAULT 0,
    effective_date DATE,
    submitted_at TIMESTAMP(3),
    submitted_by_id TEXT,
    approved_at TIMESTAMP(3),
    released_at TIMESTAMP(3),
    released_by_id TEXT,
    superseded_at TIMESTAMP(3),
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_revisions_pkey PRIMARY KEY (id),
    CONSTRAINT document_revisions_seq_key UNIQUE (document_id, seq),
    CONSTRAINT document_revisions_rev_key UNIQUE (document_id, revision),
    CONSTRAINT document_revisions_status_check CHECK (status IN ('Draft', 'InReview', 'Approved', 'Released', 'Superseded', 'Obsolete'))
);

-- Paling banyak satu revisi yang sedang dikerjakan (Draft/InReview/Approved) per dokumen.
CREATE UNIQUE INDEX IF NOT EXISTS document_revisions_open_key ON document_revisions (document_id) WHERE status IN ('Draft', 'InReview', 'Approved');

CREATE TABLE IF NOT EXISTS document_revision_files (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    revision_id TEXT NOT NULL,
    file_name TEXT NOT NULL,
    file_path TEXT NOT NULL,
    file_size BIGINT NOT NULL,
    mime_type TEXT NOT NULL,
    uploaded_by_id TEXT,
    uploaded_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_revision_files_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS document_revision_files_rev_idx ON document_revision_files (revision_id);

CREATE TABLE IF NOT EXISTS document_revision_reviews (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    revision_id TEXT NOT NULL,
    round INT NOT NULL,
    reviewer_user_id TEXT NOT NULL,
    decision TEXT NOT NULL DEFAULT 'Pending',
    note TEXT,
    decided_at TIMESTAMP(3),
    CONSTRAINT document_revision_reviews_pkey PRIMARY KEY (id),
    CONSTRAINT document_revision_reviews_key UNIQUE (revision_id, round, reviewer_user_id),
    CONSTRAINT document_revision_reviews_decision_check CHECK (decision IN ('Pending', 'Approved', 'Rejected'))
);

CREATE INDEX IF NOT EXISTS document_revision_reviews_user_idx ON document_revision_reviews (reviewer_user_id, decision);

CREATE TABLE IF NOT EXISTS document_links (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    document_id TEXT NOT NULL,
    object_type TEXT NOT NULL,
    object_id TEXT NOT NULL,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT document_links_pkey PRIMARY KEY (id),
    CONSTRAINT document_links_key UNIQUE (document_id, object_type, object_id),
    CONSTRAINT document_links_type_check CHECK (object_type IN ('InventoryItem', 'GaAsset', 'Project', 'PurchaseContract', 'Party'))
);

CREATE INDEX IF NOT EXISTS document_links_object_idx ON document_links (object_type, object_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'controlled_documents_owner_fkey') THEN
    ALTER TABLE controlled_documents ADD CONSTRAINT controlled_documents_owner_fkey FOREIGN KEY (owner_user_id) REFERENCES users(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_revisions_document_fkey') THEN
    ALTER TABLE document_revisions ADD CONSTRAINT document_revisions_document_fkey FOREIGN KEY (document_id) REFERENCES controlled_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'controlled_documents_released_fkey') THEN
    ALTER TABLE controlled_documents ADD CONSTRAINT controlled_documents_released_fkey FOREIGN KEY (released_revision_id) REFERENCES document_revisions(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_revision_files_rev_fkey') THEN
    ALTER TABLE document_revision_files ADD CONSTRAINT document_revision_files_rev_fkey FOREIGN KEY (revision_id) REFERENCES document_revisions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_revision_reviews_rev_fkey') THEN
    ALTER TABLE document_revision_reviews ADD CONSTRAINT document_revision_reviews_rev_fkey FOREIGN KEY (revision_id) REFERENCES document_revisions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_revision_reviews_user_fkey') THEN
    ALTER TABLE document_revision_reviews ADD CONSTRAINT document_revision_reviews_user_fkey FOREIGN KEY (reviewer_user_id) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'document_links_document_fkey') THEN
    ALTER TABLE document_links ADD CONSTRAINT document_links_document_fkey FOREIGN KEY (document_id) REFERENCES controlled_documents(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Modul RBAC baru "document_control": sekali saja, salin hak modul Dokumen Legal EAM ke role yang sudah ada.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'document_control', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'ga_documents'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'document_control')
ON CONFLICT (role_id, module) DO NOTHING;
