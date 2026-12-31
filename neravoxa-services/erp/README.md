# Modul ERP (`:erp`) — port fitur ENTARIS

Modul ini memindahkan seluruh fitur bisnis ENTARIS (penjualan, pembelian, persediaan, produksi,
kas & bank, akuntansi/GL, aset tetap, EAM/aset & pemeliharaan, pengajuan pembayaran, laporan,
approval) ke platform Neravoxa sebagai modul Spring Boot dengan database sendiri `db_erp`.

- Sumber acuan: `ENTARIS-main/server/src` (Express + Prisma) dan `ENTARIS-main/client/src` (React).
- Kontrak API **sama persis** dengan ENTARIS (path, query, body, bentuk JSON, status, pesan error),
  hanya diberi prefix `/api/erp` dan dibungkus `Response` platform. Klien ERP membuka `data`.
- Identitas & login milik auth platform (JWT berisi email + kode role). ERP menyimpan snapshot
  pengguna di tabel `users` db_erp (diprovisi otomatis saat akses pertama).

## Menjalankan

1. `CREATE DATABASE db_erp;` di PostgreSQL yang sama dengan db_auth (dev: `localhost:5432`).
2. Jalankan backend. Bila db_erp kosong dan `app.erp.auto-init=true` (default dev), skema
   `sql/erp_service/01_schema.sql` + data awal `02_seed.sql` dipasang otomatis. Di produksi jalankan
   kedua skrip itu manual (auto-init default `false` di profil prod).
3. Role platform ERP_ADMIN, ERP_ACCOUNTANT, ERP_PRODUCTION, ERP_VIEWER dibuat otomatis di db_auth saat
   boot (`DataInitializer`); assign ke pengguna lewat Pengaturan › Manajemen User. SUPER_ADMIN otomatis
   super-admin ERP.
4. Matriks hak akses ERP (Lihat/Edit per modul + hak khusus) dikelola di UI: ERP › Sistem ERP ›
   Pengguna & Hak Akses. Role bawaan dibuat otomatis saat boot (`ErpBootstrap`).

Uji: `./gradlew :erp:test` (PostgreSQL embedded, tanpa Docker).

## Peta paket

| Paket | Isi |
|---|---|
| `erp.entity` | 114 entity JPA + 46 enum — **dibangkitkan** dari `schema.prisma`, jangan diedit manual |
| `erp.repository` | Spring Data repository per entity — dibangkitkan |
| `erp.core` | Kernel: transaksi, JSON, error, tanggal/uang, query, GL, stok/WAC/HPP, approval, notifikasi, audit, berkas, RBAC |
| `erp.<domain>` | Port rute + service ENTARIS per domain (tabel di bawah) |

| Paket domain | Rute `/api/erp/...` |
|---|---|
| `accounting` | `coa`, `journals`, `fiscal-years`, `recurring`, `tax`, `system-accounts`, `cogs-backfill` |
| `sales` | `sales/invoices`, `quotations`, `inquiries`, `service-items`, `public` (formulir pertanyaan) |
| `fulfillment` | `sales-orders`, `delivery-orders`, `temporary-delivery-notes`, `sales-returns` |
| `pricing` | `sales-pricing/settings`, `sales-pricing/price-lists`, `sales-pricing/price`, `sales-pricing/customers`, `sales-pricing/customer-groups`, `sales-pricing/item-groups`, `sales-pricing/discount-rules`, `sales-pricing/salespeople`, `sales-pricing/incentive-settings` — Harga jual, diskon & batas kredit: grup pelanggan/barang, aturan diskon paling spesifik digabung dengan diskon daftar harga (bertingkat/dijumlah), sales (bawaan pelanggan & Sales Order), daftar harga bertingkat per pelanggan / bawaan (harga usulan form penjualan), batas & penahanan kredit pelanggan, pemeriksaan saat submit Sales Order (Off/Warn/Block, persetujuan pelampauan dengan kapabilitas `sales.credit_manage`), penahanan juga menolak Surat Jalan (tabel `13_sales_pricing.sql` + `26_sales_incentives.sql`, SQL native; kolom `sales_orders.credit_override_*`) |
| `incentive` | `sales-incentives/rebates` (+ `/{id}/statement`, `/{id}/settle`), `sales-incentives/rebate-settlements` (+ `/{id}/cancel`), `sales-incentives/commission-rules`, `sales-incentives/commission/preview`, `sales-incentives/commission-runs` (+ `/{id}/cancel`), `sales/invoices/{id}/salesperson` — Rebate & komisi penjualan: perjanjian rebate retro/progresif per pelanggan/grup, penyelesaian kumulatif → jurnal Rebate Penjualan / Uang Muka Pelanggan + kredit pelanggan (payment CustomerDeposit); komisi per baris invoice (tarif & sales terkunci, koreksi retur/invoice batal, dasar invoice terbit/lunas) → jurnal Beban Komisi / Hutang Komisi per mitra sales; posting & batal butuh kapabilitas `sales.incentive_post` (tabel `26_sales_incentives.sql`, SQL native) |
| `deliveryplan` | `delivery-schedule` (+ `/performance`), `sales-orders/{id}/schedule` (GET/PUT) — Jadwal kirim baris Sales Order: tanggal rencana × kuantitas per baris barang (total = kuantitas pesanan; tanpa jadwal = tanggal kirim SO), ubah selama SO Draft/Submitted/PartiallyDelivered (alasan wajib setelah submit + riwayat sebelum → sesudah), jadwal ikut saat edit SO Draft (`items[].sourceItemId`), kuantitas Surat Jalan non-batal dialokasikan FIFO menurut tanggal rencana (tanggal & nomor SJ yang melengkapi), rencana kirim lintas SO dengan status per hari ini dan pembagian stok saat ini ke jadwal paling awal, ketepatan kirim per periode dengan toleransi (per bulan, per pelanggan, jadwal terlambat), ringkasan di daftar SO (`deliverySchedule`) (tabel `27_delivery_schedule.sql`, SQL native) |
| `eam.ops` (izin kerja & kondisi) | `ga/maintenance/permits` (+ `/{id}/checks/{checkId}`, `/{id}/isolations/{isoId}/isolate|verify|remove`, `/{id}/gas-tests`, `/{id}/issue|suspend|resume|extend|hand-back|close|cancel`, `/work-orders/{woId}` + `/requirement`), `ga/maintenance/condition/points` (+ `/{id}/readings`), `ga/maintenance/condition/readings/{id}` — Izin kerja (PTW) dengan langkah pengamanan bawaan per jenis pekerjaan, isolasi energi LOTO (pasang–verifikasi–lepas), uji gas (O2/LEL/H2S/CO; gagal saat aktif → ditangguhkan), terbit/lanjut/perpanjang/tutup dengan kapabilitas `maintenance.permit_issue`, WO wajib izin hanya bisa mulai bila izin terbit & berlaku dan tidak bisa ditutup/dibatalkan sebelum izin ditutup; pemantauan kondisi per aset (batas waspada/alarm, interval baca) → WO korektif otomatis + notifikasi `condition_alarm` (tabel `28_work_permit_condition.sql`, SQL native) |
| `purchase` | `purchase/invoices`, `purchase-orders`, `goods-receipts`, `reports/po-outstanding`, `reports/supplier-performance` |
| `inventory` | `inventory/items`, `inventory/movements`, `inventory/dashboard`, `warehouses`, `stock-transfers`, `stock-opname` |
| `production` | `inventory/machines`, `inventory/production-processes`, `inventory/production-cost-standards`, `inventory/production-runs` (+ draf) |
| `toll` | `toll/orders`, `toll/stock`, `toll/returns`, `toll/reports`, `toll/rates` — jasa maklon & buku stok titipan pelanggan (tabel `06_toll_service.sql`, SQL native tanpa entity) |
| `taxation` | `taxation/company`, `taxation/parties`, `taxation/withholding-codes`, `taxation/unit-codes`, `taxation/items`, `taxation/pph-rules` (aturan PPh pemasok × barang; PPh otomatis baris faktur pembelian lewat `purchase/invoices/pph-defaults`: pemasok × barang → jenis PPh barang, baris jasa → default pemasok), `taxation/invoices-out` (+ ekspor XML Coretax), `taxation/invoices-in`, `taxation/withholdings` (+ ekspor XML BPPU), `taxation/vat-settlements`, `taxation/recap` — Pajak Indonesia (tabel `07_taxation.sql`, SQL native tanpa entity) |
| `bonded` | `bonded/settings`, `bonded/document-types`, `bonded/items`, `bonded/documents` (+ kandidat), `bonded/scrap` (+ `/summary`, `/{id}`, `/{id}/cancel`; scrap timbul/pemusnahan → gerakan stok `KbScrap`, sumber dokumen pabean), `bonded/reports/{inbound,outbound,mutation,production,check}` — Kawasan Berikat / IT Inventory (tabel `08_bonded_zone.sql` + `25_pph_rules_kb_scrap.sql`, SQL native tanpa entity) |
| `requisition` | `purchase-requisitions` (SPP + PO langsung), `rfqs`, `pr-approvals` (kotak persetujuan, pengganti), `approval-matrix` (jabatan, pemegang, level) — Permintaan Pembelian dengan otorisasi bertingkat per jabatan (tabel `09_purchase_requisition.sql`, SQL native tanpa entity) |
| `lotbin` | `lot-bin/settings`, `lot-bin/bins`, `lot-bin/items`, `lot-bin/lots` (+ `/{id}/trace`), `lot-bin/pending`, `lot-bin/movements/{id}` (+ `/allocations`, `/auto`), `lot-bin/auto-pick`, `lot-bin/opening`, `lot-bin/bin-transfers`, `lot-bin/stock`, `lot-bin/expiry` — Lot/batch, kedaluwarsa & rak gudang: alokasi penyimpanan/pengambilan (FEFO), pindah rak, saldo awal, pelacakan lot (tabel `10_lot_bin.sql`, SQL native tanpa entity) |
| `barcode` | `barcodes/resolve` (izin salah satu: inventory, goods_receipt, delivery_order, stock_opname), `/stock`, `/labels`, `/items` (+ `/{id}`) — Barcode gudang: pengenalan kode hasil pindai (label ERP `NVX1:<I\|B\|L\|S\|P\|C>:<id>` = satu hasil; barcode/kode barang, rak, lot, nomor seri, nomor dokumen = bisa beberapa), barcode pabrik/kemasan per barang dengan isi per pindai, data label; perubahan stok tetap lewat modul asal, dengan `POST lot-bin/movements/{id}/allocations` untuk alokasi bertahap (tabel `32_item_barcode.sql`, SQL native) |
| `manufacturing` | `boms` (+ `options`, `/{id}/copy`, `/{id}/default`), `production-orders` (+ `options`, `/{id}/release`, `/{id}/runs`, `/{id}/requisition`, `/{id}/sub-orders`, `/{id}/complete`, `/{id}/reopen`, `/{id}/cancel`), `boms/{id}/explode`, `mrp` (+ `/orders`, `/requisition`) — BOM per versi & Perintah Produksi (SPK) dan MRP bertingkat: kebutuhan & ketersediaan bahan, draft data produksi dari SPK, SPP dari kekurangan, realisasi & selisih (tabel `11_manufacturing.sql`, SQL native; kolom `production_runs.production_order_id`) |
| `quality` | `quality/settings`, `quality/plans`, `quality/pending`, `quality/movements/{id}/form`, `quality/inspections` (+ `/{id}/disposition`, `/{id}/cancel`), `quality/reports/{summary,trend}` — Mutu (QC): rencana pemeriksaan per item × tahap, pemeriksaan penerimaan & hasil produksi, tindak lanjut ketidaksesuaian, laporan mutu (tabel `12_quality.sql`, SQL native; modul RBAC `quality`) |
| `cyclecount` | `cycle-counts` (+ `/settings`, `/classes`, `/classes/{itemId}`, `/due`, `/accuracy`, `/{id}/counts`, `/{id}/submit`, `/{id}/cancel`) — Hitung siklus: kelas ABC dari nilai barang keluar (manual bisa menimpa), jatuh tempo per gudang dari Stok Opname terakhir, lembar hitung buta yang saat disubmit membuat Stok Opname penyesuaian, akurasi dengan toleransi (tabel `18_cycle_count.sql`, SQL native) |
| `paymentrun` | `payment-runs` (+ `/candidates`, `/{id}/approve`, `/{id}/reopen`, `/{id}/pay`, `/{id}/cancel`, `/{id}/bank-file`), `payment-runs/party-banks/{partyId}` — Usulan pembayaran massal ke pemasok yang jatuh tempo: rekening bank pihak, persetujuan (approval.decide, bukan pembuat), proses menjadi pembayaran FIFO per pemasok, file transfer CSV (tabel `17_payment_run.sql`, SQL native) |
| `fx` | `fx/currencies`, `/rates` (+ `/{id}`), `/rate`, `/documents` (+ `/candidates`, `/{id}`, `/{id}/settle`), `/revaluations` (+ `/preview`) — Valas: mata uang & kurs harian (kurs terakhir ≤ tanggal), penandaan invoice jual/beli bernilai valas (nilai buku tetap Rupiah), pelunasan valas lewat pembayaran biasa yang mendahulukan invoice itu + jurnal selisih kurs terealisasi (8.4), revaluasi akhir bulan ke 1.2.9/2.1.9 vs laba/rugi kurs belum terealisasi (8.5) dengan jurnal balik tanggal 1 bulan berikutnya (tabel `19_multi_currency.sql`, SQL native) |
| `consolidation` | `consolidation/entities` (+ `/{id}`, `/{id}/maps`, `/{id}/maps/auto`), `/imports` (+ `/{entityId}/{period}`), `/rates`, `/adjustments` (+ `/{id}`), `/worksheet`, `/periods` (+ `/{period}/finalize`, `/{period}/reopen`) — Konsolidasi grup per bulan: induk dari buku besar (akun neraca s.d. akhir periode, laba rugi sejak awal tahun buku; laba tahun lalu dilebur ke Laba Ditahan), entitas anak dari neraca saldo impor yang dipetakan ke akun grup (otomatis bila nomor/nama akun sama), penjabaran kurs (penutup/rata-rata/historis → selisih penjabaran), metode penuh + KNP atau proporsional, eliminasi antar perusahaan (pihak tertaut di buku induk + kode lawan di neraca saldo; selisih ke baris rekonsiliasi tanpa efek laba), eliminasi investasi (goodwill, bagian induk pasca-akuisisi, KNP), atribusi laba KNP, penyesuaian manual, final = snapshot terkunci (tabel `24_consolidation.sql`, SQL native; mesin hitung murni `ConsolidationEngine`) |
| `serial` | `serial-numbers` (+ `/{id}`, `/pending`, `/items`, `/items/{itemId}`, `/movements/{id}`, `/movements/{id}/serials`, `/movements/{id}/auto`, `/events/{eventId}`, `/opening`) — Nomor seri per unit: barang dilacak mulai tanggal tertentu, gerakan stok sejak itu perlu nomor seri sejumlah kuantitasnya (masuk = daftarkan, keluar = pilih dari stok gudang / FIFO otomatis), transfer keluar otomatis ikut ke transfer masuk, saldo awal ≤ stok per tanggal mulai, posisi & status dari event aktif, garansi dari tanggal surat jalan, trigger `trg_serial_movement_cancel` (P0SN1 → SERIAL_IN_USE) menolak pembatalan gerakan yang nomornya sudah dipakai lagi (tabel `20_serial_number.sql`, SQL native) |
| `routing` | `routing/work-centers` (+ `/{id}`), `/downtime` (+ `/{id}`), `/boms/{bomId}`, `/production-orders/{id}/reschedule`, `/operations/{id}/reports`, `/operations/{id}/reopen`, `/reports/{id}`, `/queue`, `/capacity` — Pusat kerja (kapasitas harian = jam × unit paralel × efisiensi pada hari kerja; tanggal pengecualian libur/perawatan), routing BOM (setup per SPK + proses per unit, biaya konversi standar dari tarif per jam), operasi SPK disalin dari routing saat SPK Draft dibuat/diubah dan dijadwal maju mengikuti kapasitas harian (tanpa kontensi antar-SPK), laporan pengerjaan (jam, hasil baik, reject) → realisasi jam & biaya, antrian kerja, beban vs kapasitas per hari (sisa jam operasi SPK dirilis mulai maks(rencana mulai, hari ini)) (tabel `21_routing_capacity.sql`, SQL native) |
| `kanban` | `kanban/circuits` (+ `/{id}`, `/{id}/replenish`), `/cards/{id}/empty`, `/cards/{id}/fill`, `/scan`, `/suggest`, `/replenishments` (+ `/{id}/receive`, `/{id}/cancel`) — Kanban tarik: sirkuit per barang × gudang pakai dengan kartu (Full → Empty → InProcess → Full), pengisian = kartu kosong × isi per kartu menjadi SPK Draft (ErpProductionOrderService), SPP Draft (ErpRequisitionService) atau transfer stok instan (ErpStockTransferService, kartu langsung terisi), pindai kode kartu, saran jumlah kartu dari pemakaian 90 hari × (lead time + 1), waktu siklus kartu (tabel `22_kanban.sql`, SQL native) |
| `quality` (peningkatan mutu) | `quality-improvement/ncr` (+ `/candidates`, `/{id}`, `/{id}/reviews`, `/{id}/decide`, `/{id}/actions`, `/{id}/close`, `/{id}/cancel`), `/fmea` (+ `/{id}`), `/fai` (+ `/status`, `/{id}`, `/{id}/decide`, `/{id}/reopen`) — NCR & MRB (dari pemeriksaan QC gagal/bersyarat atau manual; rekomendasi per anggota; keputusan disposisi menulis disposisi pemeriksaan lewat ErpQcService sehingga tahanan QC lepas; CAPA wajib sebelum tutup), FMEA (RPN = S×O×D, baris ≥ ambang/keparahan ≥ 9 wajib tindakan sebelum aktif, RPN setelah tindakan), FAI (karakteristik min/maks dinilai otomatis; setuju hanya bila semua lolos) (tabel `23_quality_improvement.sql`, SQL native) |
| `costing` | `cost-accounting/cost-centers`, `/branches`, `/rules/{accountId}`, `/lines` (+ `/assign`), `/reports/profit-loss`, `/budgets` (+ `/{id}/approve`, `/{id}/reopen`, `/{id}/vs-actual`) — Pusat biaya per baris jurnal (master `ga_cost_centers`; aturan akun lewat trigger `trg_journal_line_cost_center`, pilihan baris jurnal manual `costCenterId`, alokasi massal), laba rugi per pusat biaya, anggaran per bulan & anggaran vs realisasi (tabel `16_cost_center_budget.sql`, SQL native) |
| `supplier` | `approved-suppliers` (+ `/settings`, `/check`) — Pemasok Disetujui (ASL): pemasok per barang (Approved/Conditional/Blocked, masa berlaku, lead time), diperiksa saat PO diajukan (Off/Warn/Block; peringatan di `supplierWarnings`, penolakan `SUPPLIER_NOT_APPROVED`) (tabel `15_supplier_approval.sql`, SQL native) |
| `contract` | `purchase-contracts` (+ `/settings`, `/{id}`, `/{id}/activate|close|terminate|amend`, `/{id}/purchase-orders`, `/{id}/certificates` (+ `/{certId}`, `/{certId}/certify|cancel`), `/{id}/retention-releases` (+ `/{releaseId}/cancel`)) — Kontrak pembelian: kontrak pasokan/payung (harga & komitmen per baris, plafon, masa berlaku) dengan PO call-off yang dijaga `ErpContractPoGuard` (barang, satuan, harga, sisa komitmen, plafon, pemasok) dan subkontrak pekerjaan (BOQ → sertifikat progres BAP → invoice pembelian dengan PPN/PPh kontrak dan retensi ke Hutang Retensi 2.2.9, pelepasan retensi, adendum tercatat); invoice dari kontrak terkunci dari batal/revisi langsung; aktivasi/adendum/pengesahan butuh `purchase.contract_manage` (tabel `29_purchase_contracts.sql`, SQL native) |
| `project` | `projects` (+ `/options`, `/lines`, `/lines/assign`, `/category-rules` (+ `/{accountId}`), `/{id}`, `/{id}/plan`, `/{id}/progress`, `/{id}/activate|complete|reopen|close|cancel`, `/{id}/milestones` (+ `/{mid}`, `/{mid}/invoice`)) — Akuntansi proyek: WBS & anggaran biaya per aktivitas × kategori, proyek per baris jurnal (`journal_line_projects`: penandaan massal, aturan kategori per akun, otomatis dari sertifikat subkontrak proyek dan invoice termin), progres fisik tertimbang anggaran, termin → invoice penjualan, metrik EAC/EV/CPI/POC & kurang-lebih tagih, biaya terikat = sisa BOQ subkontrak aktif; modul RBAC `project`, kapabilitas `project.manage` (tabel `30_project_accounting.sql`, SQL native) |
| `document` | `documents` (+ `/reviewer-options`, `/link-options`, `/for-object`, `/{id}`, `/{id}/obsolete`, `/{id}/periodic-review`, `/{id}/revisions` (+ `/{rid}`, `/{rid}/files` (+ `/{fid}`), `/{rid}/submit`, `/{rid}/withdraw`, `/{rid}/release`), `/{id}/links` (+ `/{linkId}`), `/reviews/{rid}`) — Dokumen terkendali: revisi huruf/angka Draft → InReview (semua pemeriksa) → Approved → Released (kapabilitas `document.release`; rilis sebelumnya Superseded), tolak dengan catatan, tarik, berkas PDF/gambar per revisi, tinjauan berkala, usang, objek terkait (barang, aset, proyek, kontrak, mitra), notifikasi pemeriksa/pengaju; modul RBAC `document_control` (tabel `31_document_control.sql`, SQL native) |
| `reservation` | `stock-reservations/settings`, `stock-reservations` (+ `/{id}/release`), `stock-reservations/availability`, `stock-reservations/sources/{SalesOrder|ProductionOrder}/{id}` (+ `/release`), `pick-lists` (+ `/{id}/picked`, `/{id}/reopen`, `/{id}/deliver`, `/{id}/cancel`) — Reservasi stok per baris SO / bahan SPK × gudang (trigger `trg_stock_reservation` menolak barang keluar yang memakai reservasi dokumen lain, ERRCODE P0RS1 → `STOCK_RESERVED`) dan pick list SO → Surat Jalan dengan saran rak/lot FEFO (tabel `14_stock_reservation.sql`, SQL native) |
| `cashbank` | `payments`, `reconciliation`, `project-guarantees` |
| `deposit` | `customer-deposits`, `vendor-deposits` |
| `cashbook` | `cash-book-drafts`, `import` |
| `paymentrequest` | `payment-requests` (+ tagihan EAM), `payment-request-types` |
| `report` | `reports`, `dashboard`, `health-check`, `search` |
| `admin` | `approvals`, `notifications`, `audit-logs`, `attachments` |
| `adminsetup` | `users` (dari akun platform), `roles` (kunci = kode role platform), `settings`, `parties` |
| `eam.asset` | `ga/assets`, `ga/documents`, `ga/master`, `ga/building`, `ga/equipment`, `ga/public` (tanpa login), `fixed-assets` |
| `eam.vehicle` | `ga/vehicle` |
| `eam.ops` | `ga/inventory`, `ga/maintenance`, `ga/material-requests`, `dashboard/maintenance` |

Peta field Prisma → kolom DB: [`SCHEMA-MAP.md`](SCHEMA-MAP.md). Lisensi: [`NOTICE.md`](NOTICE.md).

---

# Panduan porting (WAJIB diikuti)

## 1. Kontrak API

- Rute Express `router.get('/x')` yang di-mount di `app.use('/api/<base>', …)` menjadi
  `@GetMapping` di controller `@RequestMapping("/api/erp/<base>")`. Path, method, nama query param,
  nama field body & respons TIDAK boleh berubah (UI ENTARIS dipakai apa adanya).
- Controller mengembalikan objek biasa (entity, `Map`, `record`, `List`, `JsonNode`) — persis apa yang
  di-`res.json(...)`. `ErpResponseAdvice` mengubahnya lewat `ErpJson` lalu membungkus ke `Response`.
- Status non-200: `ResponseEntity.status(201).body(x)` (201 create, 202 antrian approval, dst.).
- Error: `throw ErpException.business("pesan")` (= `BusinessError` → 400),
  `ErpException.of(404, "…")`, `ErpException.forbidden()`, `ErpException.conflict("…")`;
  field tambahan: `.with("rowErrors", list)`. Pesan Bahasa Indonesia **disalin persis** dari sumber.
  Jangan menangkap exception hanya untuk mengubahnya jadi 500 — `ErpExceptionHandler` sudah memetakan
  pelanggaran unik/FK ke pesan ENTARIS (P2002/P2003) dan 500 generik.
- Download berkas: kembalikan `ResponseEntity<Resource>`/`byte[]` (tidak dibungkus).

## 2. RBAC

- Gerbang per prefix rute (`requirePerm` / `requireWrite` / `requireAnyPerm` di `index.ts`) SUDAH
  dijalankan `ErpRouteGuard`. Jangan diulang.
- Cek di dalam handler: `access.requireCap("doc.cancel")` (= `requireCap`), `access.can("payment", "edit")`,
  `approvalGate.needsApproval(access.actor())`, `access.hasCap("approval.view_all")`.
- `req.user.userId` → `access.userId()`; `req.user.role` → `access.actor()` (punya `roleKeys` = semua role).

## 3. Entity, relasi, dan JSON

- Nama field Java/JSON = nama field Prisma. Kolom DB snake_case (lihat SCHEMA-MAP).
- Relasi `@ManyToOne` **read-only** (`insertable=false, updatable=false`): tulis lewat FK skalar
  (`inv.setPartyId(id)`), baca lewat relasi.
- Serialisasi meniru `include` Prisma: relasi yang **tidak di-fetch tidak muncul** di JSON; yang di-fetch
  (JOIN FETCH, `Hibernate.initialize`, atau di-set manual) muncul. Jadi `include: { customer: true, items: true }`
  = `left join fetch i.customer left join fetch i.items`.
- Sisi balik relasi 1:1 dipetakan `List<X> <nama>Ref` (fetch lewat field itu), JSON tetap `<nama>`.
- `{ ...entity, extraField }` → `ErpJson.merge(entity, ErpJson.map("extraField", v))` / `ErpJson.obj(entity).put(...)`.
- `select` Prisma yang membentuk objek parsial → bangun `Map` (`ErpJson.map(...)`/`LinkedHashMap`).
- Mengembalikan dokumen yang baru dibuat beserta relasinya: selesai menulis → `em.flush(); em.clear();`
  → muat ulang dengan JOIN FETCH. (Atau set relasi secara manual sebelum return.)
- Decimal → `BigDecimal` (JSON angka). DateTime → `Instant` (JSON `2026-10-19T00:00:00.000Z`).
- **Jangan** mengubah file di `erp.entity`/`erp.repository`/`erp.core`. Query khusus ditulis di paket
  domain (EntityManager/JPQL, `ErpQuery`, atau native SQL).

## 4. Transaksi & query

- Service: `@Service` + method `@ErpTx` (bukan `@Transactional` polos!) = `prisma.$transaction`.
  EntityManager: `@PersistenceContext(unitName = "erp") private EntityManager em;`.
- `findMany({where, include, orderBy, skip, take})` + `count` → `ErpQuery` (paginasi aman untuk fetch
  koleksi). Filter atas relasi to-many pakai subquery `exists (select 1 from X x where x.parent = i and …)`.
- `contains + mode:'insensitive'` → `lower(f) like :p` dengan `ErpQuery.contains(term)`. Dialek ERP
  (`ErpPostgreSQLDialect`) membuat JPQL `like` tanpa ESCAPE memakai escape backslash bawaan PostgreSQL,
  jadi `_`/`%` di kata kunci dicari harfiah (Hibernate standar menulis `escape ''`).
- Enum di JPQL lewat parameter (`i.status = :st`, nilai `InvoiceStatus.Paid`).
- `aggregate/groupBy` → JPQL `sum/count ... group by`. `$queryRaw` → `em.createNativeQuery(...)`
  (nama kolom snake_case; Hibernate auto-flush sebelum native query). Bila memakai `erpJdbcTemplate`
  setelah menulis lewat JPA, panggil `em.flush()` dulu.
- Klaim atomik (`updateMany where status='Draft'`) → JPQL `update ... where ... status = :draft` dan cek jumlah baris.

## 5. Kernel yang tersedia (`erp.core`)

| ENTARIS | Kernel |
|---|---|
| `generateDocumentNumber(tx, prefix, date, fy)` | `ErpDocumentNumberService.generate(prefix, date, fyId)`; seri lain: `generateFor(prefix, date, table, column)` |
| `getOpenFiscalYear(tx, date)` | `ErpFiscalYearService.getOpenFiscalYear(date)` |
| `journalEntry.create + ledger + updateAccountBalance` | `ErpGlPostingService.journal()…line(…).post()` (validasi seimbang) |
| `updateAccountBalance / updateBalancesForItems / recalculateAccountBalances / recalcPartyOutstanding / computeImpact` | `ErpAccountBalanceService` |
| `applyPartyImpact` + increment saldo mitra | `ErpPartyBalanceService` |
| `cancelJournalsByPrefix`, pembatalan jurnal | `ErpGlPostingService.cancelJournalsByPrefix/cancelJournal/cancelJournalAndRecalcParties` |
| `systemAccounts.getAccount/getAccountId/getAccounts/isCashAccount` | `ErpSystemAccountService` (+ `SystemAccountRole`), `assertCashAccount`, `assertDetailAccount`, `findByNumber` |
| `resolveWarehouseId / adjustWarehouseStock / getWarehouseStockMap` + `inventory_items.current_stock` | `ErpWarehouseStockService` (`adjustItemStock`, `setAverageCost`, `currentItemStock`) — **wajib** untuk semua perubahan stok |
| `calcWeightedAverage`, replay | `WeightedAverage.calc / replay / blendsAverage` |
| `recomputeAverageCostFromReplay`, `settleCogsBackfillForItem`, `reverseCogsSettlementsByTrigger`, `resolveCogsAccountId`, `documentMovementLockMessage` | `ErpCogsService` |
| `buildStockSnapshot` | `ErpStockSnapshotService.build(date, warehouseIds)` |
| `needsApproval / queueApproval / approvalsLink / GATED_LABELS / queueEditApproval / splitStoredPayload` | `ErpApprovalGateService` |
| eksekusi saat approve (approvalDecision) | implementasikan bean `ErpApprovalHandler` untuk documentType Anda |
| `notifyUsers / notifyRole / notifyAdmins` | `ErpNotificationService` (otomatis setelah COMMIT) |
| bagian `runNotificationChecks` (jatuh tempo, stok rendah, PO terlambat, …) | bean `ErpNotificationCheck` per domain |
| `saveAttachment / deleteAttachment / detectMimeFromMagicBytes / contentDisposition` | `ErpFileStorage` (privat) / `savePublic` (foto publik `/uploads/erp/...`) |
| `parseListPaging / parseSort / parseDateParam / localDayRange / businessToday` | `ListQuery`, `ErpDates` |
| `new Date(str)` | `ErpDates.toInstant(str)` (tanggal saja = tengah malam UTC) |
| `Decimal(...).toDecimalPlaces(2)` | `Money.round2(...)`, `Money.of(...)`, `Money.nz(...)` |
| `postVehicleServiceJournalInTx / cancelVehicleServiceJournalInTx` | `ErpVehicleServiceJournalService` |
| `withAllocationInvoiceNumbers`, `PAYMENT_ALLOCATION_PAYMENT_SELECT` | `ErpAllocationService` |
| `dueBoundaries / deriveDueState` | `ErpDates.dueBoundaries / dueState` |
| job terjadwal + advisory lock | `@Scheduled(cron = "...", zone = "Asia/Jakarta")` + `ErpJobLock.runExclusive(name, ...)` |
| audit trail | otomatis (interceptor + advice) — tidak perlu kode |

## 6. Validasi body (Zod → Java)

- Request body → `record`/kelas DTO dengan anotasi Jakarta Validation; pesan validasi disalin dari Zod
  (`@NotBlank(message = "Nomor akun wajib diisi.")`). Error pertama dikembalikan sebagai 400 `{ error }`.
- `z.coerce.number()` → `BigDecimal`/`Integer` (Jackson menerima angka & string angka). Default Zod
  (`.default(0)`) → inisialisasi field / null-check. `.refine(...)` → cek manual + `ErpException.business`.
- Tanggal di body → `String`, konversi `ErpDates.toInstant(s)` (validasi format sesuai sumber).
- Field tak dikenal diabaikan (seperti Zod). Body bebas → `JsonNode`.

## 7. Konvensi kode

- Paket `id.neravoxa.erp.<domain>`; kelas bean (controller/service/component) **diberi prefix `Erp`**
  dan nama domain (mis. `ErpSalesInvoiceController`, `ErpSalesInvoiceService`) agar nama bean unik di
  aplikasi (platform punya `NotificationService`, `UserRepository`, dst.).
- Controller tipis (padanan file `routes/*.ts`); logika di service (padanan `services/*.ts`).
- Komentar & Javadoc Bahasa Indonesia, ringkas, menjelaskan *mengapa*; pertahankan catatan bisnis penting
  dari sumber (aturan posting GL, alasan guard).
- Tidak dipindahkan: Telegram, AIRA/MCP/chat, data uji coba/dummy, backup/restore (sudah ada di platform),
  login/password/JWT (milik auth platform).

## 8. Uji

- Integrasi: kelas di `erp/src/test/java/id/neravoxa/erp/<domain>/` yang `extends ErpIntegrationTest`
  (MockMvc + PostgreSQL embedded dengan skema & seed). `asAdmin()` / `asUser(email, roles...)`,
  `ok(post(url, body))` mengembalikan `data`, `call(...)` untuk status/error. Data tidak di-rollback antar
  test — pakai kode/nama unik.
- Wajib menguji alur yang memposting GL/stok: jurnal seimbang, saldo/stock berubah, pembatalan membalik.
