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
- Menu: Persediaan & Produksi → Kawasan Berikat. Tab: Dokumen Pabean, Scrap, Laporan IT Inventory, Pemeriksaan, Master.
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
- Scrap: Catat scrap untuk scrap yang timbul di dalam kawasan — asal Produksi, Barang rusak/reject (isi barang asal dan
  jumlahnya; barang asal keluar dari persediaan), Sisa proses, atau Lainnya — dengan nilai taksiran per satuan (boleh 0).
  Barang scrap harus berkelompok Barang sisa & scrap. Pemusnahan scrap mengeluarkan scrap pada harga rata-rata; setelah
  disimpan, catat dokumen "BA Pemusnahan" (tombol Catat dokumen di detail, atau pilih "Dokumen scrap" saat membuat dokumen
  pabean). Nilainya dibukukan lawan akun Selisih Persediaan (bisa diganti). Batalkan dokumen scrap dengan alasan; ditolak
  bila scrapnya sudah terpakai atau pemusnahannya sudah tercatat di dokumen pabean. Ringkasan di atas tab menampilkan asal
  scrap (data produksi, dokumen scrap per asal) dan tujuannya (dimusnahkan, dijual lewat surat jalan, lainnya) per periode.
  Penjualan scrap tetap lewat surat jalan dan dokumen pabean pengeluarannya.
- Laporan IT Inventory (bisa diunduh Excel): pemasukan & pengeluaran per dokumen pabean; mutasi per kelompok (saldo
  awal, pemasukan, pengeluaran, penyesuaian, saldo akhir, hasil stock opname terakhir di periode, selisih); konversi
  produksi (bahan dipakai → hasil & produk samping). Pindah gudang antar-gudang berikat tidak dihitung; penyesuaian =
  hasil opname & penyesuaian manual.
- Pemeriksaan: STT, surat jalan, gerakan manual, dan pemusnahan scrap berisi barang KB di gudang berikat yang belum punya
  dokumen pabean (tombol Catat dokumen), serta item yang bergerak di gudang berikat tanpa kelompok.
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

## Perintah Produksi (SPK) & BOM
- Menu: Persediaan & Produksi → Perintah Produksi & BOM. Tab: Perintah Produksi dan BOM. Hak akses mengikuti modul Produksi.
- BOM: per produk dan versi (mis. v1, v2). Isi kuantitas dasar hasil (mis. 100 kg), bahan dengan kuantitas per kuantitas
  dasar dan toleransi susut (%), produk samping dengan nilai NRV per satuan, serta urutan proses. Satu BOM aktif per
  produk menjadi default untuk SPK baru (BOM pertama otomatis default). "Salin versi" membuat versi baru untuk
  perubahan resep; BOM yang sudah dipakai SPK tidak bisa dihapus (nonaktifkan saja). Detail BOM menampilkan estimasi
  biaya bahan per satuan dari harga rata-rata persediaan dikurangi nilai produk samping.
- SPK: pilih produk (BOM default terpilih otomatis), kuantitas rencana, gudang produksi, jadwal rencana, dan sales order
  acuan (opsional). Kebutuhan bahan = BOM × rencana ÷ kuantitas dasar × (1 + susut%). Selama Draft semua field bisa
  diubah; setelah "Rilis" kebutuhan dibekukan dan hanya jadwal/catatan yang bisa diubah.
- Detail SPK menampilkan per bahan: kebutuhan, dipakai, sisa, stok gudang produksi, kekurangan untuk SPK ini, dan
  kekurangan bila semua SPK terbuka di gudang yang sama dikerjakan. Tombol "Buat SPP kekurangan" membuat SPP draft
  (perlu hak Permintaan Pembelian) yang lalu diajukan dari menu Permintaan Pembelian.
- Mengerjakan SPK: "Buat data produksi" → isi kuantitas yang diproduksi → sistem membuat draft data produksi (bahan &
  produk samping proporsional, proses dari BOM, gudang SPK) dan membukanya di Stok & Produksi → Produksi → Draft.
  Sesuaikan dengan pemakaian aktual, lalu posting seperti biasa (termasuk alur persetujuan). SPK juga bisa dipilih
  langsung di form data produksi (kolom "Perintah produksi"). Hasil utama data produksi harus produk SPK.
- Status: Draft → Dirilis → Berjalan (otomatis saat ada data produksi terposting; kembali Dirilis bila semua data
  produksinya dibatalkan) → Selesai. "Selesaikan" wajib catatan bila hasil kurang dari rencana; SPK selesai bisa dibuka
  kembali. SPK hanya bisa dibatalkan sebelum ada data produksi; draft data produksi yang masih terbuka harus diposting
  atau dibuang dulu.
- Realisasi: progres hasil vs rencana, pemakaian bahan vs standar (kebutuhan BOM untuk hasil terposting; merah bila
  boros > 2%), produk samping, biaya bahan aktual vs standar, dan HPP rata-rata per satuan.
- Asisten AI mengingatkan SPK yang melewati rencana selesai dan SPK dirilis yang bahannya kurang.

## Perencanaan Kebutuhan Bahan (MRP) & BOM bertingkat
- Menu: Persediaan & Produksi → Perintah Produksi & BOM → tab Perencanaan (MRP).
- Permintaan: kebutuhan bahan SPK terbuka (Draft/Dirilis/Berjalan), sisa SO terbuka (sakelar "Hitung sisa SO
  terbuka"), dan stok minimum item (sakelar "Jaga stok minimum"). Pasokan: stok sendiri di semua gudang, sisa hasil SPK
  terbuka, sisa PO terbuka, dan sisa SPP yang belum dipesan.
- Bahan setengah jadi (item yang punya BOM default aktif) dipecah lagi lewat BOM-nya sampai bahan dasar (level 1, 2,
  …). Item ber-BOM yang kurang mendapat saran Produksi; bahan lain mendapat saran Beli. Kolom "untuk:" menunjukkan
  produk induk yang membutuhkannya.
- Centang saran lalu "Buat SPK" (SPK Draft per item dengan BOM default, gudang & jadwal dipilih) atau "Buat SPP" (satu
  SPP Draft). Kuantitas saran bisa diubah sebelum dibuat. Jadwal mengikuti lead time (lihat MRP berbasis waktu).
- Detail BOM → "Lihat struktur bertingkat": pohon komponen untuk kuantitas hasil tertentu, rekap bahan dasar dengan
  stoknya, dan biaya bahan dasar per satuan.
- Di detail SPK, bahan bertanda "dibuat sendiri" yang kurang dibuatkan "SPK komponen" (selesai sebelum SPK induk
  mulai); "Buat SPP kekurangan" hanya berisi bahan beli.
- BOM melingkar (komponen yang lewat BOM-nya memakai produk itu lagi) ditolak saat disimpan.

## Mutu (QC)
- Menu: Persediaan & Produksi → Mutu (QC). Tab: Perlu Diperiksa, Hasil Pemeriksaan, Laporan, Master. Hak akses modul
  Mutu (role lama mewarisi hak Stok & Gudang).
- Master → Pengaturan: aktifkan dan isi tanggal mulai. Master → Rencana pemeriksaan: satu rencana per item dan tahap
  (penerimaan barang atau hasil produksi) berisi parameter angka (batas min/maks & satuan, mis. kadar air ≤ 14 %),
  lolos/gagal (mis. bau apek), atau teks; tandai wajib/tidak dan tulis cara pengambilan sampel.
- Perlu Diperiksa: STT dan hasil produksi sejak tanggal mulai untuk item ber-rencana. Klik untuk mengisi nilai;
  centang hijau/merah menunjukkan sesuai/di luar spesifikasi. Hasil otomatis Lolos bila semua nilai sesuai, Gagal bila
  ada yang di luar batas. Penguji boleh menetapkan Gagal walau semua sesuai, atau "Diterima bersyarat" untuk hasil gagal
  — keduanya wajib catatan. Isi kuantitas ditolak bila sebagian ditolak; pilih lot bila Lot & Rak dipakai.
- Hasil Pemeriksaan: hasil gagal/bersyarat diberi tindak lanjut (retur ke pemasok — khusus penerimaan, pengerjaan
  ulang, dimusnahkan, dipakai apa adanya). Pemindahan barangnya dicatat lewat modul terkait (retur pembelian, gerakan
  stok, data produksi). Pembatalan pemeriksaan (hak pembatalan dokumen) mengembalikan gerakan ke antrian.
- Laporan: tingkat lolos dan kuantitas ditolak per pemasok dan per item (unduh Excel), serta riwayat nilai satu
  parameter (min, rata-rata, maks, jumlah di luar spesifikasi). Hasil QC juga tampil di pelacakan lot.
- Penahanan stok QC (Master → Pengaturan → "Tahan stok yang belum lolos QC"): barang yang menunggu pemeriksaan dan
  kuantitas ditolak tanpa tindak lanjut tidak bisa dikeluarkan (surat jalan, pemakaian produksi, gerakan keluar, transfer
  gudang); penyesuaian opname tetap boleh. Bila pengeluaran ditolak karena stok ditahan, periksa barangnya atau beri tindak
  lanjut di menu Mutu (QC). Tab Stok Ditahan menampilkan stok, yang belum diperiksa, yang ditolak, dan stok bebas per item
  dan gudang.
- MRP berbasis waktu: setiap item dihitung saldo proyeksinya per hari (permintaan: tanggal kirim SO, rencana mulai
  SPK; pasokan: rencana selesai SPK, tanggal kirim PO, tanggal dibutuhkan SPP). Kekurangan menjadi rencana pesanan dengan
  tanggal perlu dan tanggal mulai/pesan = tanggal perlu − lead time; yang tanggal mulainya sudah lewat ditandai
  "Terlambat". Atur lead time beli/produksi, pesanan minimum, dan kelipatan lewat ikon pengaturan di samping item.
  Bahan untuk rencana produksi dibutuhkan pada tanggal mulai produksinya. "Buat SPK" membuat satu SPK per rencana
  pesanan dengan jadwalnya; "Buat SPP" memakai tanggal dibutuhkan paling awal.
- Pesan tindakan MRP: bila SPK, PO, atau SPP datang setelah dibutuhkan, MRP menyarankan "Majukan dari tanggal X ke
  tanggal Y" untuk dokumen itu (bukan pesanan baru) — hubungi pemasok/atur ulang jadwal SPK-nya. Pasokan yang tidak
  dibutuhkan ditandai "Berlebih" dan bisa ditunda atau dibatalkan.

## Reservasi Stok & Pick List
- Menu: Persediaan & Produksi → Reservasi & Pick List. Tab: Ketersediaan, Reservasi, Pick list, Pengaturan.
- Aktifkan dulu di tab Pengaturan. Saat aktif, stok yang direservasi tidak bisa dikeluarkan untuk dokumen lain
  (Surat Jalan, pemakaian produksi, transfer, keluar manual) — dijaga database, pesan errornya menyebut stok & reservasinya.
- Reservasi dibuat dari detail Sales Order (tombol Reservasi stok) atau detail SPK (tombol Reservasi bahan), per gudang:
  isi kuantitas per baris, atau Reservasi semua yang tersedia (kekurangan dilaporkan).
- Reservasi menyusut sendiri saat barang dikirim/dipakai dan habis saat SO/SPK selesai atau dibatalkan; bisa dilepas manual.
- Ketersediaan = stok − ditahan QC − direservasi, per barang × gudang. Angka negatif berarti reservasi melebihi stok.
- Pick list: dari detail SO (Buat pick list) atau tab Pick list. Baris = sisa barang SO di satu gudang, dengan saran rak/lot
  FEFO bila Lot & Rak aktif. Alur: Terbuka → isi kuantitas terambil (Terambil) → Buat Surat Jalan. Bisa dicetak.

## Hitung Siklus (cycle count)
- Menu: Persediaan & Produksi → Hitung Siklus. Tab: Jatuh tempo, Lembar hitung, Kelas ABC, Akurasi & pengaturan.
- Kelas ABC otomatis dari nilai barang keluar periode dasar (bawaan 365 hari): A s.d. 80% nilai kumulatif, B s.d. 95%, sisanya C
  (barang tanpa pergerakan = C). Kelas bisa ditetapkan manual per barang.
- Frekuensi hitung bawaan: A tiap 30 hari, B 90 hari, C 180 hari. Jatuh tempo per gudang dihitung dari Stok Opname terakhir barang itu.
- Lembar hitung: pilih barang jatuh tempo (atau 20 teratas) → cetak lembar kosong → isi hasil hitung (hitung buta: stok sistem
  disembunyikan) → Submit: dibuat Stok Opname penyesuaian otomatis, lalu tampil stok sistem, selisih, dan nilainya.
- Akurasi: baris tepat bila selisih ≤ toleransi (bawaan 2%) dari stok sistem, per kelas, 90 hari terakhir.

## Nomor Seri
- Menu: Persediaan & Produksi → Nomor Seri. Tab: Perlu nomor seri, Daftar nomor seri, Barang & saldo awal. Hak akses modul
  Persediaan (ubah butuh hak ubah).
- Aktifkan per barang di tab Barang & saldo awal → Lacak barang: tanggal mulai, masa garansi (bulan, dihitung dari tanggal surat
  jalan), dan awalan nomor (untuk mengisi urutan otomatis, mis. PMP-0001). Stok yang sudah ada sebelum tanggal mulai
  didaftarkan lewat tombol Saldo awal per gudang (maksimal sebanyak stok per tanggal mulai).
- Setiap gerakan stok barang itu sejak tanggal mulai (STT, surat jalan, retur, transfer, opname, produksi) muncul di tab Perlu
  nomor seri sampai nomornya lengkap sejumlah kuantitas. Barang masuk: ketik/tempel/pindai nomor, atau Isi urutan; nomor lama
  boleh dipakai lagi bila sedang tidak di stok (mis. retur pelanggan — sistem menyarankan nomor yang pernah dikirim ke
  pelanggan itu). Barang keluar: pilih nomor yang ada di stok gudang itu, pindai, atau Pilih otomatis (paling lama masuk dulu).
- Transfer stok: nomor yang dipilih untuk transfer keluar otomatis ikut tercatat di gudang tujuan.
- Daftar nomor seri menunjukkan status (Di gudang, Terkirim, Dalam transfer, Keluar, Belum masuk), posisi atau pelanggan
  tujuan, dan garansi (s.d. tanggal / habis). Klik nomor untuk riwayat lengkap masuk-keluarnya.
- Nomor seri bisa dilepas dari gerakan selama belum dipakai gerakan sesudahnya. Dokumen yang gerakannya sudah memakai nomor
  seri di gerakan lain (mis. STT yang unitnya sudah dikirim) tidak bisa dibatalkan sampai nomor itu dilepas dulu.

## Pindai Gudang (barcode)
- Menu: Persediaan & Produksi → Pindai Gudang. Dipakai di HP (kamera) atau dengan pemindai USB/Bluetooth. Kamera butuh
  alamat HTTPS dan izin kamera di browser. Pilih gudang di atas supaya daftar pekerjaan hanya untuk gudang itu.
- Cek: pindai barang, rak, lot, atau nomor seri → stok per gudang dan per rak/lot, atau isi rak. Memindai pick list atau
  lembar hitung langsung membuka pekerjaannya.
- Simpan: barang masuk yang belum punya rak/lot. Pindai barang → pindai rak dan lot → isi jumlah → Simpan ke rak. Boleh
  bertahap ke beberapa rak. Butuh Lot & Rak aktif.
- Pindah rak: pindai rak asal → barang atau lot → rak tujuan → jumlah → Pindahkan (nomor PRK-…, hanya dalam satu gudang).
- Ambil: buka pick list (pindai QR di cetakannya atau pilih), pindai barang; jumlah dijaga tidak melebihi daftar. Selesai
  ambil mengubah status menjadi Terambil; Surat Jalan tetap dibuat dari Reservasi & Pick List.
- Hitung: isi lembar Hitung Siklus dengan pindai lalu Simpan hitungan. Submit (penyesuaian stok) tetap di menu Hitung Siklus.
- Draf Ambil dan Hitung disimpan per akun dan per dokumen di browser pada perangkat yang dipakai.
- Bila hasil atau catatan di lembar hitung sudah berubah, penyimpanan dibatalkan. Bandingkan draf dengan hasil terbaru.
  Pada tab Hitung, pilih Gunakan hasil terbaru untuk membuang draf baris itu saja, periksa ulang, lalu simpan kembali.
- Form STT dan dialog Nomor Seri juga punya kotak pindai. Di STT dari PO, pindaian pertama mengganti jumlah sisa PO dengan
  hasil hitung, berikutnya menambah.

## Label & Barcode
- Menu: Persediaan & Produksi → Label & Barcode. Cetak label: pilih jenis (barang, rak, lot, nomor seri), isi jumlah per baris,
  pilih ukuran (50×30, 70×40, 100×50 mm, atau A4 isi 24 stiker 70×37 mm), Cetak label. Di dialog cetak pakai margin Tidak ada
  dan skala 100%.
- Barcode barang: daftarkan barcode pabrik atau kemasan. Isi per pindai = jumlah satuan stok yang ditambahkan sekali pindai,
  mis. barcode dus isi 12 → 12. Satu barcode hanya untuk satu barang. Kode barang dan label cetakan ERP tidak perlu didaftarkan.

## Pusat Kerja & Kapasitas (routing)
- Menu: Persediaan & Produksi → Pusat Kerja & Kapasitas. Tab: Beban kapasitas, Antrian kerja, Routing BOM, Pusat kerja,
  Hari libur. Hak akses modul Produksi.
- Pusat kerja = mesin, lini, atau regu: jam kerja per hari, jumlah unit paralel, efisiensi %, hari kerja, tarif per jam
  (tenaga kerja + overhead) dan pusat biaya opsional. Kapasitas harian = jam × unit × efisiensi.
- Routing BOM: operasi bernomor (10, 20, …) dengan pusat kerja, waktu setup (menit, sekali per SPK) dan waktu proses (menit
  per unit hasil). Biaya konversi standar per batch dihitung dari tarif per jam. Menyalin BOM ikut menyalin routing.
- SPK: operasi disalin dari routing BOM saat SPK Draft dibuat/diubah; jam rencana = (setup + proses × kuantitas) / 60.
  Jadwal maju dari rencana mulai SPK mengikuti kapasitas harian dan hari libur; perkiraan selesai yang melewati rencana
  selesai SPK ditandai. Tombol Jadwal ulang menghitung ulang (Draft: salin ulang dari routing).
- Laporan pengerjaan: dari detail SPK atau tab Antrian kerja → Lapor: tanggal, jam kerja, hasil baik, reject, operator;
  centang "Operasi ini selesai" untuk menutup operasi. Realisasi jam × tarif = biaya konversi realisasi. Laporan bisa
  dibatalkan; operasi selesai bisa dibuka lagi.
- Beban kapasitas: sisa jam operasi SPK yang sudah dirilis (opsional SPK Draft) dibebankan mulai rencana mulainya (paling
  cepat hari ini) per pusat kerja per hari; hijau < 85%, kuning 85–100%, merah = kelebihan beban (geser rencana mulai SPK,
  tambah jam/unit, atau lembur). Penjadwalan SPK tidak otomatis menghindari bentrok antar-SPK.
- Hari libur/perawatan: tanggal (atau rentang) dengan jam tersedia (0 = tutup), untuk semua atau satu pusat kerja; jadwal
  SPK yang belum dikerjakan dihitung ulang otomatis.

## Kanban
- Menu: Persediaan & Produksi → Kanban. Tab: Papan kanban, Pengisian. Hak akses modul Persediaan; membuat pengisian juga
  butuh hak ubah dokumen tujuannya (Produksi untuk SPK, SPP untuk pembelian, Transfer Stok untuk transfer).
- Sirkuit = satu barang di satu gudang pakai: sumber pengisian (Produksi → SPK Draft dari BOM bawaan/terpilih, Pembelian →
  SPP Draft dengan pemasok usulan, Transfer → transfer stok dari gudang sumber), isi per kartu (kontainer), jumlah kartu,
  lead time. Form menampilkan saran jumlah kartu dari pemakaian rata-rata 90 hari.
- Alur kartu: Terisi → (kontainer habis dipakai) Kosongkan → Buat pengisian (semua kartu kosong jadi satu dokumen, jumlah =
  kartu × isi) → Dalam pengisian → Terima (kartu terisi kembali). Transfer langsung memindahkan stok dan kartunya langsung
  terisi; bila stok sumber kurang, pengisian ditolak dan kartu tetap kosong.
- Kartu bisa dipindai di papan (mode Kosongkan atau Isi kembali) dengan kodenya, mis. KB-202611-0001-03; kartu bisa dicetak
  dari detail sirkuit. Status sirkuit: Aman, Perlu diisi (ada kartu kosong), Semua kartu keluar (tidak ada kontainer terisi).
- Membatalkan pengisian mengembalikan kartu jadi kosong; SPK/SPP-nya dibatalkan terpisah. Jumlah kartu hanya bisa dikurangi
  bila kartu yang dihapus sedang terisi.

## NCR, FMEA & FAI (peningkatan mutu)
- Menu: Persediaan & Produksi → NCR, FMEA & FAI. Tab: Ketidaksesuaian (MRB), FMEA, Artikel pertama (FAI). Hak akses modul
  Mutu (QC).
- NCR: Buat NCR → Dari pemeriksaan QC (pilih pemeriksaan gagal/bersyarat yang belum ditindaklanjuti; barang, gudang, jumlah
  ditolak, dan pemasok terisi otomatis) atau Manual (keluhan pelanggan / temuan internal). Anggota MRB mengirim rekomendasi
  disposisi (pakai apa adanya, perbaiki, retur ke pemasok, buang); Putuskan menyimpan keputusan — pakai apa adanya wajib
  alasan — dan untuk NCR dari pemeriksaan sekaligus menjadi tindak lanjut pemeriksaan itu sehingga tahanan QC lepas.
  Isi akar masalah, tindakan perbaikan & pencegahan, penanggung jawab, batas waktu; Tutup NCR setelah akar masalah dan
  tindakan perbaikan terisi. NCR yang belum diputuskan bisa dibatalkan dengan alasan. Tindakan lewat batas ditandai merah.
- FMEA: per proses/desain (opsional barang). Tiap baris: langkah, mode kegagalan, dampak, penyebab, kontrol, nilai
  keparahan/kejadian/deteksi 1–10 → RPN. Baris dengan RPN ≥ ambang (bawaan 100) atau keparahan ≥ 9 wajib punya tindakan
  sebelum FMEA diaktifkan; setelah tindakan dilakukan, isi nilai baru → RPN setelah tindakan. FMEA aktif diarsipkan, bukan dihapus.
- FAI: per barang (dan pemasok, atau produksi sendiri) dengan alasan (barang/pemasok baru, perubahan desain/proses,
  kualifikasi ulang). Karakteristik dengan batas min/maks dinilai otomatis dari hasil ukur; karakteristik atribut diisi
  Lolos/Gagal. Setujui hanya bila semua lolos; Tolak wajib catatan; Buka kembali untuk uji ulang.
