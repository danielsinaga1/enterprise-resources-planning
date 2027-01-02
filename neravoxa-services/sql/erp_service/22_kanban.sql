-- ─────────────────────────────────────────────────────────────────────
-- Kanban: pengisian ulang tarik (pull) dengan kartu.
--
--  * kanban_circuits       : sirkuit per barang × gudang pakai: sumber pengisian (Production → SPK Draft dari BOM,
--                            Purchase → SPP Draft, Transfer → transfer stok dari gudang sumber), isi per kartu/kontainer,
--                            lead time.
--  * kanban_cards          : kartu sirkuit: Full (kontainer terisi), Empty (dipakai habis → sinyal isi ulang),
--                            InProcess (dokumen pengisian sudah dibuat). Kartu yang dikurangi dinonaktifkan.
--  * kanban_replenishments : dokumen pengisian per sirkuit (gabungan kartu kosong): jumlah = kartu × isi kartu;
--                            Open → Received (kartu kembali Full) atau Cancelled (kartu kembali Empty).
--  * kanban_events         : riwayat kartu (Emptied, Ordered, Filled, Reset) untuk waktu siklus.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–21.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS kanban_circuits (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    code TEXT NOT NULL,
    item_id TEXT NOT NULL,
    warehouse_id TEXT NOT NULL,
    -- Production | Purchase | Transfer
    supply_type TEXT NOT NULL,
    source_warehouse_id TEXT,
    supplier_id TEXT,
    bom_id TEXT,
    container_qty NUMERIC(15,3) NOT NULL,
    lead_time_days INTEGER NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kanban_circuits_pkey PRIMARY KEY (id),
    CONSTRAINT kanban_circuits_code_key UNIQUE (code),
    CONSTRAINT kanban_circuits_item_wh_key UNIQUE (item_id, warehouse_id),
    CONSTRAINT kanban_circuits_supply_check CHECK (supply_type IN ('Production', 'Purchase', 'Transfer')),
    CONSTRAINT kanban_circuits_qty_check CHECK (container_qty > 0),
    CONSTRAINT kanban_circuits_lead_check CHECK (lead_time_days BETWEEN 0 AND 365)
);

CREATE TABLE IF NOT EXISTS kanban_cards (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    circuit_id TEXT NOT NULL,
    card_no INTEGER NOT NULL,
    -- Full | Empty | InProcess
    status TEXT NOT NULL DEFAULT 'Full',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    emptied_at TIMESTAMP(3),
    replenishment_id TEXT,
    filled_at TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kanban_cards_pkey PRIMARY KEY (id),
    CONSTRAINT kanban_cards_no_key UNIQUE (circuit_id, card_no),
    CONSTRAINT kanban_cards_status_check CHECK (status IN ('Full', 'Empty', 'InProcess'))
);

CREATE TABLE IF NOT EXISTS kanban_replenishments (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    number TEXT NOT NULL,
    circuit_id TEXT NOT NULL,
    date DATE NOT NULL,
    supply_type TEXT NOT NULL,
    card_count INTEGER NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    -- ProductionOrder | PurchaseRequisition | StockTransfer
    document_type TEXT NOT NULL,
    document_id TEXT NOT NULL,
    document_number TEXT NOT NULL,
    -- Open | Received | Cancelled
    status TEXT NOT NULL DEFAULT 'Open',
    received_at TIMESTAMP(3),
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kanban_replenishments_pkey PRIMARY KEY (id),
    CONSTRAINT kanban_replenishments_number_key UNIQUE (number),
    CONSTRAINT kanban_replenishments_status_check CHECK (status IN ('Open', 'Received', 'Cancelled'))
);

CREATE TABLE IF NOT EXISTS kanban_events (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    card_id TEXT NOT NULL,
    circuit_id TEXT NOT NULL,
    -- Emptied | Ordered | Filled | Reset
    event TEXT NOT NULL,
    replenishment_id TEXT,
    -- Filled: menit sejak kartu dikosongkan (waktu siklus pengisian).
    cycle_minutes INTEGER,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT kanban_events_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS kanban_cards_circuit_idx ON kanban_cards (circuit_id);
CREATE INDEX IF NOT EXISTS kanban_replenishments_circuit_idx ON kanban_replenishments (circuit_id, status);
CREATE INDEX IF NOT EXISTS kanban_events_circuit_idx ON kanban_events (circuit_id, created_at);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_circuits_item_fkey') THEN
    ALTER TABLE kanban_circuits ADD CONSTRAINT kanban_circuits_item_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_circuits_wh_fkey') THEN
    ALTER TABLE kanban_circuits ADD CONSTRAINT kanban_circuits_wh_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_circuits_source_wh_fkey') THEN
    ALTER TABLE kanban_circuits ADD CONSTRAINT kanban_circuits_source_wh_fkey FOREIGN KEY (source_warehouse_id) REFERENCES warehouses(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_circuits_supplier_fkey') THEN
    ALTER TABLE kanban_circuits ADD CONSTRAINT kanban_circuits_supplier_fkey FOREIGN KEY (supplier_id) REFERENCES parties(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_circuits_bom_fkey') THEN
    ALTER TABLE kanban_circuits ADD CONSTRAINT kanban_circuits_bom_fkey FOREIGN KEY (bom_id) REFERENCES boms(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_cards_circuit_fkey') THEN
    ALTER TABLE kanban_cards ADD CONSTRAINT kanban_cards_circuit_fkey FOREIGN KEY (circuit_id) REFERENCES kanban_circuits(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_replenishments_circuit_fkey') THEN
    ALTER TABLE kanban_replenishments ADD CONSTRAINT kanban_replenishments_circuit_fkey FOREIGN KEY (circuit_id) REFERENCES kanban_circuits(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_cards_replenishment_fkey') THEN
    ALTER TABLE kanban_cards ADD CONSTRAINT kanban_cards_replenishment_fkey FOREIGN KEY (replenishment_id) REFERENCES kanban_replenishments(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'kanban_events_card_fkey') THEN
    ALTER TABLE kanban_events ADD CONSTRAINT kanban_events_card_fkey FOREIGN KEY (card_id) REFERENCES kanban_cards(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;
