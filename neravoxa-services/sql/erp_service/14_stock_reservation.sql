-- ─────────────────────────────────────────────────────────────────────
-- Reservasi stok & pick list.
--
--  * stock_reservation_settings: aktif/tidak. Saat aktif, stok yang direservasi tidak boleh dikeluarkan untuk dokumen
--                                lain (trigger trg_stock_reservation di stock_movements).
--  * stock_reservations        : reservasi per baris Sales Order atau baris bahan SPK × gudang. Kuantitas terbuka
--                                (view stock_reservation_open) = min(kuantitas reservasi, sisa baris yang belum dikirim /
--                                dipakai); otomatis 0 bila SO/SPK selesai atau dibatalkan. Dilepas manual (is_released).
--  * pick_lists, pick_list_lines: daftar ambil gudang dari Sales Order (dengan saran rak/lot FEFO bila Lot & Rak aktif),
--                                konfirmasi kuantitas terambil, lalu menjadi Surat Jalan.
--
-- Modul hak akses: memakai Stok & Gudang (inventory) — reservasi juga boleh dibuat pemegang hak ubah Sales Order / SPK.
-- ERRCODE P0RS1 dipetakan ErpExceptionHandler ke HTTP 400 dengan pesan trigger.
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–13.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS stock_reservation_settings (
    id TEXT NOT NULL DEFAULT 'default',
    is_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    updated_by_id TEXT,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT stock_reservation_settings_pkey PRIMARY KEY (id)
);

INSERT INTO stock_reservation_settings (id) SELECT 'default' WHERE NOT EXISTS (SELECT 1 FROM stock_reservation_settings WHERE id = 'default');

CREATE TABLE IF NOT EXISTS stock_reservations (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    item_id TEXT NOT NULL,
    warehouse_id TEXT NOT NULL,
    source_type TEXT NOT NULL,
    source_id TEXT NOT NULL,
    source_line_id TEXT NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    notes TEXT,
    is_released BOOLEAN NOT NULL DEFAULT FALSE,
    release_reason TEXT,
    released_at TIMESTAMP(3),
    released_by_id TEXT,
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT stock_reservations_pkey PRIMARY KEY (id),
    CONSTRAINT stock_reservations_source_check CHECK (source_type IN ('SalesOrder', 'ProductionOrder')),
    CONSTRAINT stock_reservations_qty_check CHECK (quantity > 0)
);

-- Satu reservasi aktif per baris sumber × gudang (mengubah kuantitas = memperbarui baris ini).
CREATE UNIQUE INDEX IF NOT EXISTS stock_reservations_line_active_idx ON stock_reservations (source_line_id, warehouse_id) WHERE is_released = FALSE;
CREATE INDEX IF NOT EXISTS stock_reservations_item_wh_idx ON stock_reservations (item_id, warehouse_id) WHERE is_released = FALSE;
CREATE INDEX IF NOT EXISTS stock_reservations_source_idx ON stock_reservations (source_type, source_id);

CREATE TABLE IF NOT EXISTS pick_lists (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    pick_number TEXT NOT NULL,
    date DATE NOT NULL,
    warehouse_id TEXT NOT NULL,
    sales_order_id TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'Open',
    notes TEXT,
    delivery_order_id TEXT,
    picked_at TIMESTAMP(3),
    picked_by_id TEXT,
    cancel_reason TEXT,
    cancelled_at TIMESTAMP(3),
    created_by_id TEXT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pick_lists_pkey PRIMARY KEY (id),
    CONSTRAINT pick_lists_number_key UNIQUE (pick_number),
    CONSTRAINT pick_lists_status_check CHECK (status IN ('Open', 'Picked', 'Delivered', 'Cancelled'))
);

CREATE TABLE IF NOT EXISTS pick_list_lines (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    pick_list_id TEXT NOT NULL,
    line_no INTEGER NOT NULL,
    sales_order_item_id TEXT NOT NULL,
    item_id TEXT NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    picked_qty NUMERIC(15,3),
    location_hint TEXT,
    CONSTRAINT pick_list_lines_pkey PRIMARY KEY (id),
    CONSTRAINT pick_list_lines_qty_check CHECK (quantity > 0 AND (picked_qty IS NULL OR picked_qty >= 0))
);

-- Satu pick list aktif (Open/Picked) per Sales Order × gudang.
CREATE UNIQUE INDEX IF NOT EXISTS pick_lists_so_wh_active_idx ON pick_lists (sales_order_id, warehouse_id) WHERE status IN ('Open', 'Picked');
CREATE INDEX IF NOT EXISTS pick_lists_date_idx ON pick_lists (date);
CREATE INDEX IF NOT EXISTS pick_list_lines_list_idx ON pick_list_lines (pick_list_id);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_reservations_item_id_fkey') THEN
    ALTER TABLE stock_reservations ADD CONSTRAINT stock_reservations_item_id_fkey FOREIGN KEY (item_id) REFERENCES inventory_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'stock_reservations_warehouse_id_fkey') THEN
    ALTER TABLE stock_reservations ADD CONSTRAINT stock_reservations_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pick_lists_warehouse_id_fkey') THEN
    ALTER TABLE pick_lists ADD CONSTRAINT pick_lists_warehouse_id_fkey FOREIGN KEY (warehouse_id) REFERENCES warehouses(id) ON DELETE RESTRICT ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pick_lists_sales_order_id_fkey') THEN
    ALTER TABLE pick_lists ADD CONSTRAINT pick_lists_sales_order_id_fkey FOREIGN KEY (sales_order_id) REFERENCES sales_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pick_lists_delivery_order_id_fkey') THEN
    ALTER TABLE pick_lists ADD CONSTRAINT pick_lists_delivery_order_id_fkey FOREIGN KEY (delivery_order_id) REFERENCES delivery_orders(id) ON DELETE SET NULL ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pick_list_lines_pick_list_id_fkey') THEN
    ALTER TABLE pick_list_lines ADD CONSTRAINT pick_list_lines_pick_list_id_fkey FOREIGN KEY (pick_list_id) REFERENCES pick_lists(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'pick_list_lines_so_item_id_fkey') THEN
    ALTER TABLE pick_list_lines ADD CONSTRAINT pick_list_lines_so_item_id_fkey FOREIGN KEY (sales_order_item_id) REFERENCES sales_order_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
END $$;

-- Kuantitas reservasi yang masih terbuka: dibatasi sisa baris sumber yang belum dikirim (SO) / dipakai (SPK);
-- 0 bila dokumen sumber sudah selesai, dibatalkan, atau masih draft.
CREATE OR REPLACE VIEW stock_reservation_open AS
SELECT r.id, r.item_id, r.warehouse_id, r.source_type, r.source_id, r.source_line_id, r.quantity,
       GREATEST(0, LEAST(r.quantity, COALESCE(CASE r.source_type
           WHEN 'SalesOrder' THEN (
               SELECT CASE WHEN so.status IN ('Submitted', 'PartiallyDelivered') THEN soi.quantity - soi.delivered_qty ELSE 0 END
               FROM sales_order_items soi JOIN sales_orders so ON so.id = soi.sales_order_id WHERE soi.id = r.source_line_id)
           WHEN 'ProductionOrder' THEN (
               SELECT CASE WHEN po.status IN ('Released', 'InProgress') THEN pol.required_qty - COALESCE((
                   SELECT SUM(ri.quantity) FROM production_run_items ri JOIN production_runs pr ON pr.id = ri.production_run_id
                   WHERE pr.production_order_id = pol.production_order_id AND pr.is_cancelled = FALSE AND ri.item_id = pol.item_id
                     AND ri.line_type = 'Input'), 0) ELSE 0 END
               FROM production_order_lines pol JOIN production_orders po ON po.id = pol.production_order_id WHERE pol.id = r.source_line_id)
       END, 0))) AS open_qty
FROM stock_reservations r
WHERE r.is_released = FALSE;

-- Reservasi terbuka item × gudang milik dokumen LAIN (bukan SO p_so / SPK p_po); 0 bila fitur nonaktif.
CREATE OR REPLACE FUNCTION stock_reserved_for_others(p_item TEXT, p_wh TEXT, p_so TEXT, p_po TEXT) RETURNS NUMERIC AS $$
  SELECT CASE WHEN s.is_enabled THEN COALESCE((
      SELECT SUM(o.open_qty) FROM stock_reservation_open o
      WHERE o.item_id = p_item AND o.warehouse_id = p_wh
        AND NOT (o.source_type = 'SalesOrder' AND p_so IS NOT NULL AND o.source_id = p_so)
        AND NOT (o.source_type = 'ProductionOrder' AND p_po IS NOT NULL AND o.source_id = p_po)), 0)
    ELSE 0 END
  FROM stock_reservation_settings s WHERE s.id = 'default';
$$ LANGUAGE sql STABLE;

CREATE OR REPLACE FUNCTION stock_reservation_check() RETURNS trigger AS $$
DECLARE
  v_so TEXT;
  v_po TEXT;
  v_reserved NUMERIC;
  v_stock NUMERIC;
  v_item TEXT;
  v_wh TEXT;
BEGIN
  IF NEW.warehouse_id IS NULL THEN
    RETURN NULL;
  END IF;
  IF NEW.reference_type = 'DeliveryOrder' THEN
    SELECT sales_order_id INTO v_so FROM delivery_orders WHERE id = NEW.reference_id;
  ELSIF NEW.reference_type = 'ProductionRun' THEN
    SELECT production_order_id INTO v_po FROM production_runs WHERE id = NEW.reference_id;
  END IF;
  v_reserved := COALESCE(stock_reserved_for_others(NEW.item_id, NEW.warehouse_id, v_so, v_po), 0);
  IF v_reserved <= 0.0005 THEN
    RETURN NULL;
  END IF;
  SELECT current_stock INTO v_stock FROM inventory_stocks WHERE item_id = NEW.item_id AND warehouse_id = NEW.warehouse_id;
  IF COALESCE(v_stock, 0) < v_reserved - 0.0005 THEN
    SELECT name INTO v_item FROM inventory_items WHERE id = NEW.item_id;
    SELECT name INTO v_wh FROM warehouses WHERE id = NEW.warehouse_id;
    RAISE EXCEPTION 'Stok % di % tinggal % setelah gerakan %, sedangkan % sudah direservasi untuk pesanan/SPK lain. Pakai stok yang belum direservasi, atau lepas reservasinya di menu Reservasi & Pick List.',
      v_item, v_wh, erp_qty_text(v_stock), NEW.movement_number, erp_qty_text(v_reserved)
      USING ERRCODE = 'P0RS1';
  END IF;
  RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_stock_reservation ON stock_movements;
CREATE CONSTRAINT TRIGGER trg_stock_reservation
AFTER INSERT ON stock_movements
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW
WHEN (NEW.movement_type IN ('Out', 'TransferOut') AND NEW.is_cancelled = FALSE)
EXECUTE FUNCTION stock_reservation_check();
