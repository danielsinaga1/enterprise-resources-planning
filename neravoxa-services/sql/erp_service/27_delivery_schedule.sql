-- ─────────────────────────────────────────────────────────────────────
-- Jadwal kirim baris Sales Order (padanan IFS "Customer Order Line – Planned Delivery Date / Delivery Schedule",
-- "Customer Order Lines to Deliver", dan analisis ketepatan kirim).
--
--  * sales_order_schedules     : rencana kirim per baris barang SO — tanggal rencana × kuantitas. Total kuantitas jadwal
--                                sebuah baris harus sama dengan kuantitas pesanannya. Baris tanpa jadwal memakai satu
--                                jadwal bawaan: seluruh kuantitas pada tanggal kirim SO (expected_delivery; tanpa tanggal
--                                bila kosong). Baris jasa tidak punya jadwal kirim.
--                                Kuantitas terkirim (baris Surat Jalan non-batal) dialokasikan FIFO ke jadwal menurut
--                                tanggal rencana; tanggal selesai sebuah jadwal = tanggal Surat Jalan yang melengkapinya.
--                                Semua status jadwal (terkirim, sebagian, terlambat, ketepatan kirim) diturunkan saat dibaca.
--  * sales_order_schedule_logs : riwayat perubahan jadwal (sebelum → sesudah per baris) beserta alasannya. Alasan wajib
--                                bila SO sudah disubmit (perubahan janji kirim ke pelanggan).
--
-- Jadwal ikut terbawa saat SO Draft diedit (baris dicocokkan lewat sourceItemId); bila kuantitas baris berubah, jadwal
-- terakhir ditambah atau jadwal paling akhir dikurangi.
-- Modul hak akses: Sales Order (sales_order) untuk mengubah jadwal; halaman Jadwal Kirim juga terbuka untuk Surat Jalan
-- (delivery_order).
--
-- Idempoten: aman dijalankan ulang. Dipasang otomatis saat boot bila app.erp.auto-init=true;
-- untuk produksi jalankan manual setelah 01–26.
-- ─────────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS sales_order_schedules (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    sales_order_id TEXT NOT NULL,
    sales_order_item_id TEXT NOT NULL,
    planned_date DATE NOT NULL,
    quantity NUMERIC(15,3) NOT NULL,
    notes TEXT,
    created_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_order_schedules_pkey PRIMARY KEY (id),
    CONSTRAINT sales_order_schedules_qty_check CHECK (quantity > 0)
);

-- Satu jadwal per baris × tanggal (dua kiriman di hari yang sama = satu jadwal).
CREATE UNIQUE INDEX IF NOT EXISTS sales_order_schedules_line_date_idx ON sales_order_schedules (sales_order_item_id, planned_date);
CREATE INDEX IF NOT EXISTS sales_order_schedules_so_idx ON sales_order_schedules (sales_order_id);
CREATE INDEX IF NOT EXISTS sales_order_schedules_date_idx ON sales_order_schedules (planned_date);

CREATE TABLE IF NOT EXISTS sales_order_schedule_logs (
    id TEXT NOT NULL DEFAULT (gen_random_uuid())::text,
    sales_order_id TEXT NOT NULL,
    reason TEXT,
    changes JSONB NOT NULL DEFAULT '[]'::jsonb,
    changed_by_id TEXT,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT sales_order_schedule_logs_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS sales_order_schedule_logs_so_idx ON sales_order_schedule_logs (sales_order_id, created_at);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_order_schedules_so_fkey') THEN
    ALTER TABLE sales_order_schedules ADD CONSTRAINT sales_order_schedules_so_fkey FOREIGN KEY (sales_order_id) REFERENCES sales_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_order_schedules_item_fkey') THEN
    ALTER TABLE sales_order_schedules ADD CONSTRAINT sales_order_schedules_item_fkey FOREIGN KEY (sales_order_item_id) REFERENCES sales_order_items(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_order_schedules_user_fkey') THEN
    ALTER TABLE sales_order_schedules ADD CONSTRAINT sales_order_schedules_user_fkey FOREIGN KEY (created_by_id) REFERENCES users(id) ON DELETE SET NULL;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_order_schedule_logs_so_fkey') THEN
    ALTER TABLE sales_order_schedule_logs ADD CONSTRAINT sales_order_schedule_logs_so_fkey FOREIGN KEY (sales_order_id) REFERENCES sales_orders(id) ON DELETE CASCADE ON UPDATE CASCADE;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'sales_order_schedule_logs_user_fkey') THEN
    ALTER TABLE sales_order_schedule_logs ADD CONSTRAINT sales_order_schedule_logs_user_fkey FOREIGN KEY (changed_by_id) REFERENCES users(id) ON DELETE SET NULL;
  END IF;
END $$;
