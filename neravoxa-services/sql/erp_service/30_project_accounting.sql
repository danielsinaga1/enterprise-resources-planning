-- ─────────────────────────────────────────────────────────────────────
-- Akuntansi proyek (padanan IFS "Project" + "Project Cost/Revenue" + "Project Invoicing" sederhana).
--
--  * projects                 : proyek PRJ-YYYYMM-NNNN dengan pelanggan, manajer, masa proyek, nilai kontrak (pendapatan
--                               sebelum PPN), akun pendapatan & PPN/PPh/termin untuk penagihan. Status Planned → Active →
--                               Completed → Closed; Planned tanpa transaksi boleh dibatalkan (Cancelled).
--  * project_activities       : WBS satu tingkat (kode, nama, rencana mulai/selesai, progres % fisik).
--  * project_budget_lines     : anggaran biaya per aktivitas × kategori (Material, Labor, Subcontract, Equipment,
--                               Overhead, Other).
--  * journal_line_projects    : proyek (+ aktivitas, kategori biaya) per baris jurnal — penandaan massal, otomatis dari
--                               dokumen (invoice termin, sertifikat subkontrak), atau baris jurnal manual. Realisasi =
--                               baris jurnal berstatus Submitted: biaya = debit − kredit (akun beban/aset), pendapatan =
--                               kredit − debit (akun pendapatan).
--  * account_project_categories: kategori biaya bawaan per akun saat baris akun itu ditandai ke proyek.
--  * project_milestones       : rencana penagihan (termin) → invoice penjualan baris jasa ke akun pendapatan proyek; baris
--                               pendapatannya otomatis ditandai ke proyek.
--  * purchase_contracts.project_id / project_activity_id: subkontrak proyek — sertifikat progres yang disahkan menandai
--                               baris biayanya ke proyek (kategori Subcontract); sisa BOQ yang belum disertifikasi =
--                               biaya terikat (committed).
--
-- Modul hak akses baru "project" (disalin sekali dari hak modul Jurnal). Mengaktifkan, menyelesaikan, menutup, membatalkan
-- proyek, dan menagih termin butuh kapabilitas project.manage.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–29.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS projects (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    project_number TEXT NOT NULL,
    name TEXT NOT NULL,
    customer_id TEXT,
    manager_user_id TEXT,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    status TEXT NOT NULL DEFAULT 'Planned',
    contract_value NUMERIC(15,2) NOT NULL DEFAULT 0,
    revenue_account_id TEXT,
    tax_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    pph_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    payment_term_days INT,
    description TEXT,
    activated_at TIMESTAMP(3),
    activated_by_id TEXT,
    completed_at TIMESTAMP(3),
    completed_by_id TEXT,
    closed_at TIMESTAMP(3),
    closed_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    cancelled_by_id TEXT,
    cancel_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT projects_pkey PRIMARY KEY (id),
    CONSTRAINT projects_number_key UNIQUE (project_number),
    CONSTRAINT projects_status_check CHECK (status IN ('Planned', 'Active', 'Completed', 'Closed', 'Cancelled')),
    CONSTRAINT projects_dates_check CHECK (end_date >= start_date),
    CONSTRAINT projects_value_check CHECK (contract_value >= 0),
    CONSTRAINT projects_tax_check CHECK (tax_pct >= 0 AND tax_pct <= 100 AND pph_pct >= 0 AND pph_pct <= 100),
    CONSTRAINT projects_term_check CHECK (payment_term_days IS NULL OR (payment_term_days >= 0 AND payment_term_days <= 365))
);

CREATE INDEX IF NOT EXISTS projects_status_idx ON projects (status);
CREATE INDEX IF NOT EXISTS projects_customer_idx ON projects (customer_id);

CREATE TABLE IF NOT EXISTS project_activities (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    project_id TEXT NOT NULL,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    planned_start DATE,
    planned_end DATE,
    progress_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    progress_updated_at TIMESTAMP(3),
    progress_updated_by_id TEXT,
    notes TEXT,
    CONSTRAINT project_activities_pkey PRIMARY KEY (id),
    CONSTRAINT project_activities_code_key UNIQUE (project_id, code),
    CONSTRAINT project_activities_progress_check CHECK (progress_pct >= 0 AND progress_pct <= 100),
    CONSTRAINT project_activities_dates_check CHECK (planned_start IS NULL OR planned_end IS NULL OR planned_end >= planned_start)
);

CREATE INDEX IF NOT EXISTS project_activities_project_idx ON project_activities (project_id);

CREATE TABLE IF NOT EXISTS project_budget_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    project_id TEXT NOT NULL,
    activity_id TEXT NOT NULL,
    category TEXT NOT NULL,
    amount NUMERIC(15,2) NOT NULL,
    CONSTRAINT project_budget_lines_pkey PRIMARY KEY (id),
    CONSTRAINT project_budget_lines_key UNIQUE (activity_id, category),
    CONSTRAINT project_budget_lines_category_check CHECK (category IN ('Material', 'Labor', 'Subcontract', 'Equipment', 'Overhead', 'Other')),
    CONSTRAINT project_budget_lines_amount_check CHECK (amount >= 0)
);

CREATE INDEX IF NOT EXISTS project_budget_lines_project_idx ON project_budget_lines (project_id);

CREATE TABLE IF NOT EXISTS journal_line_projects (
    journal_entry_account_id TEXT NOT NULL,
    project_id TEXT NOT NULL,
    activity_id TEXT,
    category TEXT,
    source TEXT NOT NULL DEFAULT 'Manual',
    assigned_by_id TEXT,
    assigned_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT journal_line_projects_pkey PRIMARY KEY (journal_entry_account_id),
    CONSTRAINT journal_line_projects_source_check CHECK (source IN ('Manual', 'Bulk', 'Document')),
    CONSTRAINT journal_line_projects_category_check CHECK (category IS NULL OR category IN ('Material', 'Labor', 'Subcontract', 'Equipment', 'Overhead', 'Other'))
);

CREATE INDEX IF NOT EXISTS journal_line_projects_project_idx ON journal_line_projects (project_id);
CREATE INDEX IF NOT EXISTS journal_line_projects_activity_idx ON journal_line_projects (activity_id);

CREATE TABLE IF NOT EXISTS account_project_categories (
    account_id TEXT NOT NULL,
    category TEXT NOT NULL,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT account_project_categories_pkey PRIMARY KEY (account_id),
    CONSTRAINT account_project_categories_category_check CHECK (category IN ('Material', 'Labor', 'Subcontract', 'Equipment', 'Overhead', 'Other'))
);

CREATE TABLE IF NOT EXISTS project_milestones (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    project_id TEXT NOT NULL,
    activity_id TEXT,
    seq INT NOT NULL,
    name TEXT NOT NULL,
    planned_date DATE NOT NULL,
    amount NUMERIC(15,2) NOT NULL,
    notes TEXT,
    sales_invoice_id TEXT,
    invoiced_at TIMESTAMP(3),
    invoiced_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT project_milestones_pkey PRIMARY KEY (id),
    CONSTRAINT project_milestones_amount_check CHECK (amount > 0)
);

CREATE INDEX IF NOT EXISTS project_milestones_project_idx ON project_milestones (project_id);

ALTER TABLE purchase_contracts ADD COLUMN IF NOT EXISTS project_id TEXT;
ALTER TABLE purchase_contracts ADD COLUMN IF NOT EXISTS project_activity_id TEXT;
CREATE INDEX IF NOT EXISTS purchase_contracts_project_idx ON purchase_contracts (project_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'projects_customer_fkey') THEN
    ALTER TABLE projects ADD CONSTRAINT projects_customer_fkey FOREIGN KEY (customer_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'projects_manager_fkey') THEN
    ALTER TABLE projects ADD CONSTRAINT projects_manager_fkey FOREIGN KEY (manager_user_id) REFERENCES users(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'projects_revenue_account_fkey') THEN
    ALTER TABLE projects ADD CONSTRAINT projects_revenue_account_fkey FOREIGN KEY (revenue_account_id) REFERENCES accounts(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_activities_project_fkey') THEN
    ALTER TABLE project_activities ADD CONSTRAINT project_activities_project_fkey FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_budget_lines_project_fkey') THEN
    ALTER TABLE project_budget_lines ADD CONSTRAINT project_budget_lines_project_fkey FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_budget_lines_activity_fkey') THEN
    ALTER TABLE project_budget_lines ADD CONSTRAINT project_budget_lines_activity_fkey FOREIGN KEY (activity_id) REFERENCES project_activities(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'journal_line_projects_line_fkey') THEN
    ALTER TABLE journal_line_projects ADD CONSTRAINT journal_line_projects_line_fkey FOREIGN KEY (journal_entry_account_id) REFERENCES journal_entry_accounts(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'journal_line_projects_project_fkey') THEN
    ALTER TABLE journal_line_projects ADD CONSTRAINT journal_line_projects_project_fkey FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'journal_line_projects_activity_fkey') THEN
    ALTER TABLE journal_line_projects ADD CONSTRAINT journal_line_projects_activity_fkey FOREIGN KEY (activity_id) REFERENCES project_activities(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'account_project_categories_account_fkey') THEN
    ALTER TABLE account_project_categories ADD CONSTRAINT account_project_categories_account_fkey FOREIGN KEY (account_id) REFERENCES accounts(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_milestones_project_fkey') THEN
    ALTER TABLE project_milestones ADD CONSTRAINT project_milestones_project_fkey FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_milestones_activity_fkey') THEN
    ALTER TABLE project_milestones ADD CONSTRAINT project_milestones_activity_fkey FOREIGN KEY (activity_id) REFERENCES project_activities(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'project_milestones_invoice_fkey') THEN
    ALTER TABLE project_milestones ADD CONSTRAINT project_milestones_invoice_fkey FOREIGN KEY (sales_invoice_id) REFERENCES sales_invoices(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contracts_project_fkey') THEN
    ALTER TABLE purchase_contracts ADD CONSTRAINT purchase_contracts_project_fkey FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_contracts_project_activity_fkey') THEN
    ALTER TABLE purchase_contracts ADD CONSTRAINT purchase_contracts_project_activity_fkey FOREIGN KEY (project_activity_id) REFERENCES project_activities(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;

-- Modul RBAC baru "project": sekali saja, salin hak modul Jurnal ke role yang sudah ada.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'project', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'journal'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'project')
ON CONFLICT (role_id, module) DO NOTHING;
