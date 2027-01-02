-- ─────────────────────────────────────────────────────────────────────
-- Permintaan Pembelian (SPP) → Permintaan Penawaran (RFQ) → Purchase Order, dengan otorisasi bertingkat per jabatan.
--
--  * approval_positions / approval_position_members : jabatan otorisasi dan pemegangnya (user ERP).
--  * approval_delegations                         : pengganti sementara (user A diwakili user B pada rentang tanggal).
--  * pr_approval_levels                           : matriks otorisasi — level n wajib bila total SPP ≥ min_amount;
--                                                   disetujui berurutan oleh pemegang jabatan level tsb (atau penggantinya).
--  * purchase_requisitions(_items)                : SPP-YYYYMM-NNNN (Draft → PendingApproval → Approved; Rejected,
--                                                   Cancelled, Closed).
--  * pr_approval_steps                            : jejak persetujuan per putaran pengajuan.
--  * rfqs, rfq_items, rfq_suppliers, rfq_quotes   : RFQ-YYYYMM-NNNN ke beberapa pemasok, harga penawaran per baris,
--                                                   pemenang per baris, lalu dibuatkan PO.
--  * pr_po_links                                  : kuantitas baris SPP yang sudah dipesan per PO (PO batal tidak dihitung).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–08.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS approval_positions (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    name TEXT NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT approval_positions_pkey PRIMARY KEY (id),
    CONSTRAINT approval_positions_code_key UNIQUE (code)
);

CREATE TABLE IF NOT EXISTS approval_position_members (
    position_id TEXT NOT NULL,
    user_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT approval_position_members_pkey PRIMARY KEY (position_id, user_id)
);

CREATE TABLE IF NOT EXISTS approval_delegations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    from_user_id TEXT NOT NULL,
    to_user_id TEXT NOT NULL,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    reason TEXT,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT approval_delegations_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS pr_approval_levels (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    level_no INTEGER NOT NULL,
    position_id TEXT NOT NULL,
    -- level wajib bila total SPP ≥ min_amount (level 1 biasanya 0 = semua SPP)
    min_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pr_approval_levels_pkey PRIMARY KEY (id),
    CONSTRAINT pr_approval_levels_level_no_key UNIQUE (level_no)
);

CREATE TABLE IF NOT EXISTS purchase_requisitions (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    pr_number TEXT NOT NULL,
    date DATE NOT NULL,
    requester_id TEXT NOT NULL,
    department TEXT,
    needed_by DATE,
    warehouse_id TEXT,
    purpose TEXT,
    notes TEXT,
    -- status: Draft | PendingApproval | Approved | Rejected | Cancelled | Closed
    status TEXT NOT NULL DEFAULT 'Draft',
    total_estimated NUMERIC(18,2) NOT NULL DEFAULT 0,
    approval_round INTEGER NOT NULL DEFAULT 0,
    current_level INTEGER,
    submitted_at TIMESTAMP(3),
    approved_at TIMESTAMP(3),
    rejected_at TIMESTAMP(3),
    cancelled_at TIMESTAMP(3),
    closed_at TIMESTAMP(3),
    close_reason TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT purchase_requisitions_pkey PRIMARY KEY (id),
    CONSTRAINT purchase_requisitions_pr_number_key UNIQUE (pr_number)
);

CREATE TABLE IF NOT EXISTS purchase_requisition_items (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    requisition_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    inventory_item_id TEXT,
    item_name TEXT NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    unit TEXT NOT NULL,
    estimated_rate NUMERIC(15,2) NOT NULL DEFAULT 0,
    estimated_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    suggested_party_id TEXT,
    notes TEXT,
    CONSTRAINT purchase_requisition_items_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS pr_approval_steps (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    requisition_id TEXT NOT NULL,
    round INTEGER NOT NULL,
    level_no INTEGER NOT NULL,
    position_id TEXT NOT NULL,
    position_name TEXT NOT NULL,
    min_amount NUMERIC(18,2) NOT NULL DEFAULT 0,
    -- status: Waiting | Pending | Approved | Rejected | Revision | Skipped
    status TEXT NOT NULL DEFAULT 'Waiting',
    decided_by_id TEXT,
    -- diisi bila diputuskan oleh pengganti: user yang diwakili
    on_behalf_of_id TEXT,
    decided_at TIMESTAMP(3),
    note TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pr_approval_steps_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS rfqs (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    rfq_number TEXT NOT NULL,
    date DATE NOT NULL,
    due_date DATE,
    requisition_id TEXT,
    -- status: Open | Awarded | Cancelled
    status TEXT NOT NULL DEFAULT 'Open',
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT rfqs_pkey PRIMARY KEY (id),
    CONSTRAINT rfqs_rfq_number_key UNIQUE (rfq_number)
);

CREATE TABLE IF NOT EXISTS rfq_items (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    rfq_id TEXT NOT NULL,
    requisition_item_id TEXT,
    line_no INTEGER NOT NULL,
    inventory_item_id TEXT,
    item_name TEXT NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    unit TEXT NOT NULL,
    awarded_supplier_id TEXT,
    purchase_order_id TEXT,
    CONSTRAINT rfq_items_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS rfq_suppliers (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    rfq_id TEXT NOT NULL,
    party_id TEXT NOT NULL,
    -- status: Invited | Quoted | Declined
    status TEXT NOT NULL DEFAULT 'Invited',
    quote_ref TEXT,
    quote_date DATE,
    valid_until DATE,
    lead_days INTEGER,
    payment_term_days INTEGER,
    notes TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT rfq_suppliers_pkey PRIMARY KEY (id),
    CONSTRAINT rfq_suppliers_rfq_party_key UNIQUE (rfq_id, party_id)
);

CREATE TABLE IF NOT EXISTS rfq_quotes (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    rfq_supplier_id TEXT NOT NULL,
    rfq_item_id TEXT NOT NULL,
    unit_price NUMERIC(15,2) NOT NULL,
    tax_pct NUMERIC(5,2) NOT NULL DEFAULT 0,
    notes TEXT,
    CONSTRAINT rfq_quotes_pkey PRIMARY KEY (id),
    CONSTRAINT rfq_quotes_supplier_item_key UNIQUE (rfq_supplier_id, rfq_item_id)
);

CREATE TABLE IF NOT EXISTS pr_po_links (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    requisition_item_id TEXT NOT NULL,
    purchase_order_id TEXT NOT NULL,
    rfq_id TEXT,
    quantity NUMERIC(15,3) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pr_po_links_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS purchase_requisitions_status_idx ON purchase_requisitions (status);
CREATE INDEX IF NOT EXISTS purchase_requisitions_requester_id_idx ON purchase_requisitions (requester_id);
CREATE INDEX IF NOT EXISTS purchase_requisitions_date_idx ON purchase_requisitions (date);
CREATE INDEX IF NOT EXISTS purchase_requisition_items_requisition_id_idx ON purchase_requisition_items (requisition_id);
CREATE INDEX IF NOT EXISTS pr_approval_steps_requisition_id_idx ON pr_approval_steps (requisition_id, round);
CREATE INDEX IF NOT EXISTS pr_approval_steps_pending_idx ON pr_approval_steps (status, position_id);
CREATE INDEX IF NOT EXISTS approval_position_members_user_id_idx ON approval_position_members (user_id);
CREATE INDEX IF NOT EXISTS approval_delegations_to_user_id_idx ON approval_delegations (to_user_id);
CREATE INDEX IF NOT EXISTS rfq_items_rfq_id_idx ON rfq_items (rfq_id);
CREATE INDEX IF NOT EXISTS rfq_suppliers_rfq_id_idx ON rfq_suppliers (rfq_id);
CREATE INDEX IF NOT EXISTS rfq_quotes_rfq_item_id_idx ON rfq_quotes (rfq_item_id);
CREATE INDEX IF NOT EXISTS pr_po_links_requisition_item_id_idx ON pr_po_links (requisition_item_id);
CREATE INDEX IF NOT EXISTS pr_po_links_purchase_order_id_idx ON pr_po_links (purchase_order_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approval_position_members_position_id_fkey') THEN
    ALTER TABLE approval_position_members ADD CONSTRAINT approval_position_members_position_id_fkey FOREIGN KEY (position_id) REFERENCES approval_positions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approval_position_members_user_id_fkey') THEN
    ALTER TABLE approval_position_members ADD CONSTRAINT approval_position_members_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approval_delegations_from_user_id_fkey') THEN
    ALTER TABLE approval_delegations ADD CONSTRAINT approval_delegations_from_user_id_fkey FOREIGN KEY (from_user_id) REFERENCES users(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'approval_delegations_to_user_id_fkey') THEN
    ALTER TABLE approval_delegations ADD CONSTRAINT approval_delegations_to_user_id_fkey FOREIGN KEY (to_user_id) REFERENCES users(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pr_approval_levels_position_id_fkey') THEN
    ALTER TABLE pr_approval_levels ADD CONSTRAINT pr_approval_levels_position_id_fkey FOREIGN KEY (position_id) REFERENCES approval_positions(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_requisitions_requester_id_fkey') THEN
    ALTER TABLE purchase_requisitions ADD CONSTRAINT purchase_requisitions_requester_id_fkey FOREIGN KEY (requester_id) REFERENCES users(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_requisitions_warehouse_id_fkey') THEN
    ALTER TABLE purchase_requisitions ADD CONSTRAINT purchase_requisitions_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_requisition_items_requisition_id_fkey') THEN
    ALTER TABLE purchase_requisition_items ADD CONSTRAINT purchase_requisition_items_requisition_id_fkey FOREIGN KEY (requisition_id) REFERENCES purchase_requisitions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_requisition_items_inventory_item_id_fkey') THEN
    ALTER TABLE purchase_requisition_items ADD CONSTRAINT purchase_requisition_items_inventory_item_id_fkey FOREIGN KEY (inventory_item_id) REFERENCES inventory_items(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'purchase_requisition_items_suggested_party_id_fkey') THEN
    ALTER TABLE purchase_requisition_items ADD CONSTRAINT purchase_requisition_items_suggested_party_id_fkey FOREIGN KEY (suggested_party_id) REFERENCES parties(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pr_approval_steps_requisition_id_fkey') THEN
    ALTER TABLE pr_approval_steps ADD CONSTRAINT pr_approval_steps_requisition_id_fkey FOREIGN KEY (requisition_id) REFERENCES purchase_requisitions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfqs_requisition_id_fkey') THEN
    ALTER TABLE rfqs ADD CONSTRAINT rfqs_requisition_id_fkey FOREIGN KEY (requisition_id) REFERENCES purchase_requisitions(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfq_items_rfq_id_fkey') THEN
    ALTER TABLE rfq_items ADD CONSTRAINT rfq_items_rfq_id_fkey FOREIGN KEY (rfq_id) REFERENCES rfqs(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfq_suppliers_rfq_id_fkey') THEN
    ALTER TABLE rfq_suppliers ADD CONSTRAINT rfq_suppliers_rfq_id_fkey FOREIGN KEY (rfq_id) REFERENCES rfqs(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfq_suppliers_party_id_fkey') THEN
    ALTER TABLE rfq_suppliers ADD CONSTRAINT rfq_suppliers_party_id_fkey FOREIGN KEY (party_id) REFERENCES parties(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfq_quotes_rfq_supplier_id_fkey') THEN
    ALTER TABLE rfq_quotes ADD CONSTRAINT rfq_quotes_rfq_supplier_id_fkey FOREIGN KEY (rfq_supplier_id) REFERENCES rfq_suppliers(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'rfq_quotes_rfq_item_id_fkey') THEN
    ALTER TABLE rfq_quotes ADD CONSTRAINT rfq_quotes_rfq_item_id_fkey FOREIGN KEY (rfq_item_id) REFERENCES rfq_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pr_po_links_requisition_item_id_fkey') THEN
    ALTER TABLE pr_po_links ADD CONSTRAINT pr_po_links_requisition_item_id_fkey FOREIGN KEY (requisition_item_id) REFERENCES purchase_requisition_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pr_po_links_purchase_order_id_fkey') THEN
    ALTER TABLE pr_po_links ADD CONSTRAINT pr_po_links_purchase_order_id_fkey FOREIGN KEY (purchase_order_id) REFERENCES purchase_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Modul RBAC baru "purchase_requisition": sekali saja, salin hak modul PO ke role yang sudah ada.
INSERT INTO role_permissions (id, role_id, module, can_view, can_edit)
SELECT gen_random_uuid()::text, rp.role_id, 'purchase_requisition', rp.can_view, rp.can_edit
FROM role_permissions rp
WHERE rp.module = 'purchase_order'
  AND NOT EXISTS (SELECT 1 FROM role_permissions x WHERE x.module = 'purchase_requisition')
ON CONFLICT (role_id, module) DO NOTHING;
