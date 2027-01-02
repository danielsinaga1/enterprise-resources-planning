-- ─────────────────────────────────────────────────────────────────────
-- BOM (Bill of Materials) & Perintah Produksi (SPK).
--
--  * boms                   : resep produk per versi (BOM-YYYYMM-NNNN): kuantitas dasar hasil, aktif, satu default per produk.
--  * bom_lines              : bahan (Input, + toleransi susut %) dan produk samping (ByProduct, + nilai NRV per satuan)
--                             per kuantitas dasar hasil.
--  * bom_processes          : urutan proses produksi (master production_processes) yang disalin ke data produksi.
--  * production_orders      : perintah produksi (SPK-YYYYMM-NNNN): produk, BOM, kuantitas rencana, gudang produksi,
--                             tanggal rencana, SO acuan (opsional). Draft → Released → InProgress → Completed | Cancelled.
--  * production_order_lines : kebutuhan bahan & produk samping untuk kuantitas rencana (diturunkan dari BOM saat Draft,
--                             beku setelah dirilis).
--  * production_order_requisitions : SPP yang dibuat dari kekurangan bahan SPK.
--  * production_runs.production_order_id : data produksi yang mengerjakan SPK. Realisasi (hasil, pemakaian bahan,
--                             produk samping) dihitung dari data produksi yang tidak dibatalkan.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–10.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS boms (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    bom_number TEXT NOT NULL,
    item_id TEXT NOT NULL,
    version TEXT NOT NULL,
    name TEXT,
    output_qty NUMERIC(15,3) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    is_default BOOLEAN NOT NULL DEFAULT FALSE,
    notes TEXT,
    created_by_id TEXT,
    updated_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT boms_pkey PRIMARY KEY (id),
    CONSTRAINT boms_bom_number_key UNIQUE (bom_number),
    CONSTRAINT boms_item_version_key UNIQUE (item_id, version),
    CONSTRAINT boms_output_qty_check CHECK (output_qty > 0)
);

CREATE TABLE IF NOT EXISTS bom_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    bom_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    line_type TEXT NOT NULL,
    item_id TEXT NOT NULL,
    quantity NUMERIC(15,4) NOT NULL,
    scrap_pct NUMERIC(6,2) NOT NULL DEFAULT 0,
    unit_value NUMERIC(20,2),
    notes TEXT,
    CONSTRAINT bom_lines_pkey PRIMARY KEY (id),
    CONSTRAINT bom_lines_type_check CHECK (line_type IN ('Input', 'ByProduct')),
    CONSTRAINT bom_lines_quantity_check CHECK (quantity > 0),
    CONSTRAINT bom_lines_scrap_check CHECK (scrap_pct >= 0 AND scrap_pct < 100)
);

CREATE TABLE IF NOT EXISTS bom_processes (
    bom_id TEXT NOT NULL,
    process_id TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    CONSTRAINT bom_processes_pkey PRIMARY KEY (bom_id, process_id)
);

CREATE TABLE IF NOT EXISTS production_orders (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    order_number TEXT NOT NULL,
    date DATE NOT NULL,
    item_id TEXT NOT NULL,
    bom_id TEXT NOT NULL,
    planned_qty NUMERIC(15,3) NOT NULL,
    warehouse_id TEXT NOT NULL,
    planned_start DATE,
    planned_end DATE,
    sales_order_id TEXT,
    status TEXT NOT NULL DEFAULT 'Draft',
    notes TEXT,
    completion_note TEXT,
    cancel_reason TEXT,
    released_at TIMESTAMP(3),
    released_by_id TEXT,
    completed_at TIMESTAMP(3),
    completed_by_id TEXT,
    cancelled_at TIMESTAMP(3),
    cancelled_by_id TEXT,
    created_by_id TEXT NOT NULL,
    updated_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT production_orders_pkey PRIMARY KEY (id),
    CONSTRAINT production_orders_order_number_key UNIQUE (order_number),
    CONSTRAINT production_orders_planned_qty_check CHECK (planned_qty > 0),
    CONSTRAINT production_orders_status_check CHECK (status IN ('Draft', 'Released', 'InProgress', 'Completed', 'Cancelled'))
);

CREATE TABLE IF NOT EXISTS production_order_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    production_order_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    line_type TEXT NOT NULL,
    item_id TEXT NOT NULL,
    required_qty NUMERIC(15,3) NOT NULL,
    scrap_pct NUMERIC(6,2) NOT NULL DEFAULT 0,
    unit_value NUMERIC(20,2),
    notes TEXT,
    CONSTRAINT production_order_lines_pkey PRIMARY KEY (id),
    CONSTRAINT production_order_lines_type_check CHECK (line_type IN ('Input', 'ByProduct'))
);

-- SPP yang dibuat dari kekurangan bahan sebuah SPK.
CREATE TABLE IF NOT EXISTS production_order_requisitions (
    production_order_id TEXT NOT NULL,
    requisition_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT production_order_requisitions_pkey PRIMARY KEY (production_order_id, requisition_id)
);

ALTER TABLE production_runs ADD COLUMN IF NOT EXISTS production_order_id TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS boms_one_default_idx ON boms (item_id) WHERE is_default;
CREATE INDEX IF NOT EXISTS boms_item_id_idx ON boms (item_id);
CREATE INDEX IF NOT EXISTS bom_lines_bom_id_idx ON bom_lines (bom_id);
CREATE INDEX IF NOT EXISTS bom_lines_item_id_idx ON bom_lines (item_id);
CREATE INDEX IF NOT EXISTS production_orders_status_idx ON production_orders (status);
CREATE INDEX IF NOT EXISTS production_orders_item_id_idx ON production_orders (item_id);
CREATE INDEX IF NOT EXISTS production_orders_bom_id_idx ON production_orders (bom_id);
CREATE INDEX IF NOT EXISTS production_order_lines_order_idx ON production_order_lines (production_order_id);
CREATE INDEX IF NOT EXISTS production_runs_production_order_idx ON production_runs (production_order_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'boms_item_id_fkey') THEN
    ALTER TABLE boms ADD CONSTRAINT boms_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_lines_bom_id_fkey') THEN
    ALTER TABLE bom_lines ADD CONSTRAINT bom_lines_bom_id_fkey FOREIGN KEY (bom_id) REFERENCES boms(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_lines_item_id_fkey') THEN
    ALTER TABLE bom_lines ADD CONSTRAINT bom_lines_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_processes_bom_id_fkey') THEN
    ALTER TABLE bom_processes ADD CONSTRAINT bom_processes_bom_id_fkey FOREIGN KEY (bom_id) REFERENCES boms(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'bom_processes_process_id_fkey') THEN
    ALTER TABLE bom_processes ADD CONSTRAINT bom_processes_process_id_fkey FOREIGN KEY (process_id) REFERENCES production_processes(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_orders_item_id_fkey') THEN
    ALTER TABLE production_orders ADD CONSTRAINT production_orders_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_orders_bom_id_fkey') THEN
    ALTER TABLE production_orders ADD CONSTRAINT production_orders_bom_id_fkey FOREIGN KEY (bom_id) REFERENCES boms(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_orders_warehouse_id_fkey') THEN
    ALTER TABLE production_orders ADD CONSTRAINT production_orders_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_orders_sales_order_id_fkey') THEN
    ALTER TABLE production_orders ADD CONSTRAINT production_orders_sales_order_id_fkey FOREIGN KEY (sales_order_id) REFERENCES sales_orders(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_lines_order_id_fkey') THEN
    ALTER TABLE production_order_lines ADD CONSTRAINT production_order_lines_order_id_fkey FOREIGN KEY (production_order_id) REFERENCES production_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_lines_item_id_fkey') THEN
    ALTER TABLE production_order_lines ADD CONSTRAINT production_order_lines_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_requisitions_order_id_fkey') THEN
    ALTER TABLE production_order_requisitions ADD CONSTRAINT production_order_requisitions_order_id_fkey FOREIGN KEY (production_order_id) REFERENCES production_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_order_requisitions_requisition_id_fkey') THEN
    ALTER TABLE production_order_requisitions ADD CONSTRAINT production_order_requisitions_requisition_id_fkey FOREIGN KEY (requisition_id) REFERENCES purchase_requisitions(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'production_runs_production_order_id_fkey') THEN
    ALTER TABLE production_runs ADD CONSTRAINT production_runs_production_order_id_fkey FOREIGN KEY (production_order_id) REFERENCES production_orders(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
END $$;

-- ------------------------------------------------------------
-- Parameter perencanaan MRP per item: lead time beli & produksi (hari), pesanan minimum, dan kelipatan pesanan.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS item_planning (
    item_id TEXT NOT NULL,
    purchase_lead_days INTEGER NOT NULL DEFAULT 0,
    production_lead_days INTEGER NOT NULL DEFAULT 0,
    min_order_qty NUMERIC(15,3),
    order_multiple NUMERIC(15,3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT item_planning_pkey PRIMARY KEY (item_id),
    CONSTRAINT item_planning_lead_check CHECK (purchase_lead_days >= 0 AND production_lead_days >= 0),
    CONSTRAINT item_planning_qty_check CHECK ((min_order_qty IS NULL OR min_order_qty >= 0) AND (order_multiple IS NULL OR order_multiple > 0))
);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'item_planning_item_id_fkey') THEN
    ALTER TABLE item_planning ADD CONSTRAINT item_planning_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
