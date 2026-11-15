# Panduan Persediaan & Produksi

## Barang dan jasa
- Menu: Persediaan & Produksi → Stok & Produksi. Daftar item persediaan (kode, satuan, stok, stok minimum, harga
  rata-rata), item jasa (layanan yang ditagihkan di invoice penjualan dan penawaran), dan riwayat pergerakan stok.
- Item bisa ditambahkan satu per satu atau diimpor dari Excel. Item yang sudah punya mutasi atau dipakai di invoice
  tidak bisa dihapus.
- Stok minimum dipakai untuk peringatan stok kritis di Dasbor; isi agar sistem bisa mengingatkan kapan perlu membeli.
- Nilai persediaan memakai harga rata-rata tertimbang (WAC).

## Pergerakan stok
- Stok masuk dari Penerimaan Barang (STT) dan hasil produksi; stok keluar dari Surat Jalan dan pemakaian produksi.
- Pergerakan manual (masuk, keluar, penyesuaian) dicatat beserta posting ke akun COA.
- Penjualan saat stok minus diizinkan hanya dengan hak khusus; HPP-nya ditandai "COGS pending" dan diselesaikan
  otomatis saat barang masuk.

## Gudang, stok per gudang, dan transfer
- Daftar Gudang: master gudang fisik/logis untuk memisahkan stok per lokasi. Gudang default tidak bisa dinonaktifkan
  sebelum gudang lain ditetapkan sebagai default.
- Stok per Gudang: posisi stok per gudang pada tanggal terpilih (dihitung mundur untuk tanggal lampau).
- Transfer Stok: memindahkan stok antar gudang dan mencetak Surat Jalan Antar Gudang (SJG) untuk supir. Stok pindah
  saat transfer disimpan; baris dipecah otomatis per batch (FIFO).

## Stok Opname
- Menu: Persediaan & Produksi → Stok Opname. Hitung fisik per gudang; kolom kosong dianggap sama dengan stok sistem.
- Selisih disesuaikan ke stok dan dijurnal otomatis saat opname difinalisasi. Mengisi harga satuan berarti
  revaluasi nilai persediaan.

## Produksi
- Input produksi (proses produksi) mengubah bahan baku menjadi produk jadi dan produk samping. Input disimpan
  sebagai draft dulu, lalu diposting setelah dicek (bisa melalui persetujuan).
- HPP output utama = bahan + biaya konversi − nilai realisasi bersih produk samping; nilai ini yang diposting ke GL.
- Data pendukung: Proses produksi (mis. Drying, Huller, Polishing, Packing — hanya untuk ketertelusuran),
  Standar biaya produksi (tarif per kg input/output), dan Mesin (kapasitas ideal untuk menghitung OEE).
- Laporan terkait: HPP per Produk, Profitabilitas per SKU, Modal Produksi per Periode, dan Laporan OEE.

## Jasa Maklon & Stok Titipan
- Menu: Persediaan & Produksi → Jasa Maklon & Titipan. Untuk pabrik yang memproses barang milik pelanggan
  (maklon/repros/jasa giling) lalu menagih ongkos prosesnya.
- Order Jasa Maklon (OJM): pelanggan, item jasa, dasar tarif (per kg bahan diproses, per kg hasil utama, atau
  borongan), tarif, ongkos minimum, PPN, target rendemen, pemilik produk samping (pelanggan atau pabrik sebagai
  kompensasi), dan tarif simpan per satuan per hari setelah masa bebas simpan. Tarif default diambil dari tarif
  khusus pelanggan, lalu tarif item jasa.
- Alur: STT Barang Titipan (barang masuk ke Stok Titipan) → Data Produksi dengan Order Jasa Maklon dipilih (bahan
  diambil dari Stok Titipan, hasil masuk Stok Titipan) → Surat Jalan Pengembalian Titipan (hasil/sisa keluar ke
  pelanggan) → Buat Invoice dari order (ongkos proses yang belum ditagih, penyesuaian ongkos minimum setelah order
  Selesai, dan biaya simpan).
- Stok Titipan terpisah dari stok perusahaan: tidak masuk nilai persediaan, harga rata-rata, opname, maupun jurnal.
  Saldo per pelanggan × item × gudang, kartu stok titipan, umur titipan, dan transfer antar gudang tersedia di tab
  Stok Titipan.
- Jurnal produksi maklon: bahan & hasil pelanggan tidak dijurnal. Biaya konversi yang dicatat di run direklas ke
  5.13 Beban Pokok Jasa Maklon (lawan 5.12). Produk samping milik pabrik masuk stok sendiri senilai NRV dengan
  lawan pendapatan jasa.
- Laporan: Rendemen Maklon (input, hasil utama, produk samping, susut, rendemen vs target per order/pelanggan) dan
  Biaya Simpan Titipan per periode. Cetak: tanda terima titipan, berita acara hasil proses, surat jalan pengembalian.
- Pembatalan berurutan: dokumen yang memakai stok titipan (pengembalian, produksi) dibatalkan lebih dulu sebelum
  STT titipannya. Order hanya bisa dibatalkan bila tidak ada dokumen aktif maupun invoice.

## Kawasan Berikat (IT Inventory)
- Menu: Persediaan & Produksi → Kawasan Berikat. Tab: Dokumen Pabean, Laporan IT Inventory, Pemeriksaan, Master.
- Master → Profil & gudang: aktifkan pencatatan, isi nama penyelenggara, nomor/tanggal izin (SKEP), kantor pabean
  pengawas, tanggal mulai pencatatan, dan gudang berikat (bawaan: semua gudang). Master → Kelompok barang: beri setiap
  item kelompok KB (bahan baku, bahan penolong, barang jadi, barang sisa & scrap, mesin, peralatan) dan pos tarif HS;
  item tanpa kelompok tidak masuk laporan. Master → Jenis dokumen: BC 2.3, BC 4.0, BC 2.7, BC 2.6.2 (pemasukan),
  BC 3.0, BC 2.5, BC 2.7, BC 2.6.1, BC 4.1, BA Pemusnahan (pengeluaran); bisa ditambah/dinonaktifkan.
- Dokumen Pabean: Dokumen pemasukan/pengeluaran → pilih jenis, nomor & tanggal pendaftaran, nomor aju (opsional),
  mitra, negara, valuta, kurs (NDPBM), nilai pabean, lalu centang STT (pemasukan) / surat jalan (pengeluaran) /
  gerakan stok manual In/Out yang dinaungi. Baris barang diambil langsung dari gerakan stok dokumen tersebut; nilai
  pabean dibagi ke baris sesuai nilai persediaan. Satu STT/surat jalan hanya boleh di satu dokumen pabean aktif, dan
  dokumen barang yang sudah tertaut tidak bisa dibatalkan sebelum dokumen pabeannya dibatalkan.
- Pemusnahan scrap: catat gerakan stok manual Out untuk barang sisa, lalu tautkan ke dokumen "BA Pemusnahan".
- Laporan IT Inventory (bisa diunduh Excel): pemasukan & pengeluaran per dokumen pabean; mutasi per kelompok (saldo
  awal, pemasukan, pengeluaran, penyesuaian, saldo akhir, hasil stock opname terakhir di periode, selisih); konversi
  produksi (bahan dipakai → hasil & produk samping). Pindah gudang antar-gudang berikat tidak dihitung; penyesuaian =
  hasil opname & penyesuaian manual.
- Pemeriksaan: STT, surat jalan, dan gerakan manual berisi barang KB di gudang berikat yang belum punya dokumen pabean
  (tombol Catat dokumen), serta item yang bergerak di gudang berikat tanpa kelompok.
- Akses petugas Bea Cukai: buat role di Manajemen User dengan hak Lihat modul Kawasan Berikat saja.

## Lot & Rak (lot/batch, kedaluwarsa, lokasi rak)
- Menu: Persediaan & Produksi → Lot & Rak. Tab: Saldo, Perlu Alokasi, Kedaluwarsa, Pindah Rak, Master. Hak akses
  mengikuti modul Stok & Gudang.
- Master → Pengaturan: aktifkan pencatatan, isi tanggal mulai (tidak bisa diubah setelah ada alokasi), dan batas
  peringatan kedaluwarsa (hari). Master → Rak: buat rak per gudang (kode unik per gudang, mis. A-01-02, zona, urutan);
  gudang yang punya rak aktif wajib mencatat setiap gerakan per rak, gudang tanpa rak tetap seperti biasa. Master →
  Item ber-lot: aktifkan pelacakan lot per item, opsional wajib tanggal kedaluwarsa dan umur simpan (kedaluwarsa lot
  baru = tanggal produksi + umur simpan bila tidak diisi). Master → Daftar lot: lot bisa dibuat lebih dulu.
- Saldo awal: stok yang sudah ada sebelum tanggal mulai dicatat lewat tab Saldo → Saldo awal (pilih item & gudang,
  isi rak/lot dan kuantitas; maksimal stok per tanggal mulai). Bagian "Belum dialokasikan" di tab Saldo menunjukkan
  selisih stok gudang dengan saldo rak/lot per item × gudang.
- Perlu Alokasi → Penyimpanan: setiap barang masuk (STT, transfer masuk, hasil produksi, penyesuaian masuk) sejak
  tanggal mulai untuk item ber-lot atau di gudang ber-rak harus ditentukan rak dan lotnya; lot baru (nomor, tanggal
  produksi, kedaluwarsa) dibuat langsung dari form. Transfer antar gudang menyarankan lot yang dikirim dari gudang asal.
- Perlu Alokasi → Pengambilan: barang keluar (surat jalan, pemakaian produksi, transfer keluar, penyesuaian keluar)
  diambil dari saldo rak/lot; tombol "Ambil otomatis (FEFO)" mengambil dari lot dengan kedaluwarsa terdekat lebih
  dulu, per gerakan atau sekaligus untuk semua gerakan. Total alokasi tidak boleh melebihi kuantitas gerakan dan saldo
  rak/lot tidak boleh negatif. Gerakan yang dibatalkan otomatis tidak dihitung lagi. Dokumen barang masuk yang isi
  rak/lot-nya sudah diambil atau dipindah tidak bisa dibatalkan; buka pelacakan lot tersebut, klik "Ubah alokasi"
  pada gerakan pengambilannya untuk mengambil dari lot/rak lain, lalu batalkan dokumennya.
- Pindah Rak: memindahkan saldo item/lot antar-rak di gudang yang sama (nomor PRK-…) tanpa mengubah stok gudang;
  bisa dibatalkan selama isi rak tujuan belum terpakai (perlu hak pembatalan dokumen).
- Kedaluwarsa: daftar lot bersaldo yang sudah lewat atau akan kedaluwarsa dalam N hari beserta lokasinya; bisa diunduh
  Excel. Pelacakan lot (klik lot): saldo per lokasi dan riwayat dari penerimaan pemasok, pindah rak, pemakaian & hasil
  produksi (lot bahan ↔ lot hasil), hingga pengiriman ke pelanggan — berguna untuk penarikan produk (recall).
