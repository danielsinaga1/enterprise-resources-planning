# Panduan Penjualan

## Alur penjualan lengkap
Pertanyaan Customer (inquiry) → Penawaran → Sales Order → Surat Jalan → Invoice Penjualan → Penerimaan Pembayaran.
Tidak semua tahap wajib: penawaran bisa langsung dikonversi ke Invoice Penjualan, dan invoice bisa dibuat tanpa
Sales Order. Retur dan uang muka customer melengkapi alur ini.

## Pertanyaan Customer (Inquiry)
- Menu: Penjualan → Pertanyaan Customer. Mencatat permintaan awal calon customer sebelum penawaran resmi,
  dari WhatsApp, telepon, email, walk-in, atau referral.
- Bila customer belum ada, inquiry dicatat sebagai prospek baru; saat dikonversi ke Penawaran, data customer
  dibuat otomatis.
- Status: Baru → Diproses → Dikonversi (sudah menjadi penawaran), atau Hilang / Ditutup bila tidak berlanjut.
- Formulir publik: bagikan QR atau link formulir tanya harga agar calon customer mengirim inquiry sendiri; tim
  sales mendapat notifikasi inquiry baru. Setiap inquiry dari QR diberi tag kanal sumbernya.
- Langkah berikutnya: buat Penawaran dari inquiry yang masih Baru/Diproses.

## Penawaran (Quotation)
- Menu: Penjualan → Penawaran. Penawaran harga ke customer sebelum menjadi Sales Order atau Invoice.
- Status: Draft → Terkirim (Sent) → Diterima (Accepted) / Ditolak (Rejected); penawaran yang lewat masa berlaku
  menjadi Kedaluwarsa (Expired).
- Setelah customer menerima: buat Sales Order dari penawaran (skema kirim barang dulu) atau langsung konversi ke
  Invoice Penjualan.

## Sales Order (SO)
- Menu: Penjualan → Sales Order. Komitmen jual sebelum Surat Jalan dan Invoice, cocok untuk skema
  "invoice dulu, kirim barang nanti" maupun pengiriman bertahap.
- Status: Draft → Submitted → Sebagian Terkirim (PartiallyDelivered) → Terkirim Penuh (FullyDelivered); atau Dibatalkan.
- SO tidak mengubah stok maupun jurnal. Langkah berikutnya setelah SO diajukan: buat Surat Jalan dari SO.
- Tiap baris barang bisa dikirim bertahap sesuai jadwal kirim (lihat bagian Jadwal kirim). Daftar Sales Order
  menampilkan tanggal kirim berikutnya dan jumlah jadwal yang terlambat.

## Harga, Diskon & Kredit
- Menu: Penjualan → Harga, Diskon & Kredit. Empat tab: Batas kredit, Daftar harga, Diskon, Pengaturan.
- Daftar harga: harga per barang atau jasa, boleh bertingkat menurut kuantitas minimum (mis. 0 kg Rp 12.000,
  100 kg ke atas Rp 11.000 diskon 2%), dengan masa berlaku opsional. Satu daftar bisa ditandai bawaan.
- Harga usulan di form Sales Order dan Penawaran: daftar harga pelanggan dulu, lalu daftar bawaan; harga tetap
  bisa diubah manual. Baris yang harganya dari daftar menampilkan "Harga dari daftar …".
- Batas kredit per pelanggan (kosong = tanpa batas). Pemakaian = piutang + nilai Sales Order aktif yang belum ditagih.
- Pengaturan cara pemeriksaan: Nonaktif, Peringatan (SO tetap bisa diajukan), atau Tolak (SO di atas batas ditolak,
  kecuali pemegang kapabilitas "Kelola batas & penahanan kredit pelanggan" menyetujui pelampauannya — tercatat di SO).
- Penahanan kredit (dengan alasan) menolak pengajuan Sales Order dan Surat Jalan pelanggan itu sampai dilepas.
- Mengubah batas, penahanan, dan pengaturan butuh kapabilitas tersebut; memilih daftar harga pelanggan cukup hak
  ubah Sales Order.
- Klik pelanggan di tab Batas kredit untuk memilih grup pelanggan dan sales bawaannya.

## Grup diskon dan aturan diskon
- Tab Diskon punya tiga bagian: Aturan diskon, Grup pelanggan, Grup barang.
- Grup pelanggan (mis. Distributor, Retail) dan grup barang (grup diskon, mis. Pupuk) dipakai aturan diskon, rebate,
  dan komisi. Satu pelanggan atau barang hanya masuk satu grup; menambahkannya ke grup lain memindahkannya.
- Aturan diskon: pelanggan tertentu, grup pelanggan, atau semua pelanggan × barang/jasa tertentu, grup barang, atau
  semua; dengan kuantitas minimum baris dan masa berlaku. Bila beberapa aturan cocok, dipakai yang paling spesifik
  (tertentu lebih spesifik daripada grup, grup daripada semua; bila sama, cakupan pelanggan didahulukan), lalu
  kuantitas minimum terbesar, lalu diskon terbesar. Hanya satu aturan per baris.
- Diskon aturan digabung dengan diskon daftar harga: Bertingkat (5% + 3% = 7,85%) atau Dijumlah (8%); pilih caranya di
  bagian atas Aturan diskon. Hasilnya mengisi kolom diskon baris Sales Order dan Penawaran, dengan keterangan
  "Daftar … · diskon …" di bawah harga; nilainya tetap bisa diubah manual.
- Grup yang masih dipakai aturan atau perjanjian rebate tidak bisa dihapus; nonaktifkan saja (grup nonaktif diabaikan).

## Rebate & Komisi
- Menu: Penjualan → Rebate & Komisi. Tab: Rebate, Komisi, Sales & aturan.
- Perjanjian rebate untuk satu pelanggan atau grup pelanggan (tiap anggota grup dihitung sendiri), cakupan barang,
  dasar nilai penjualan (DPP setelah diskon, tanpa PPN dan biaya lain) atau kuantitas, dan tingkat rebate: Retro
  (seluruh penjualan memakai tarif tingkat tertinggi yang tercapai) atau Progresif (tiap lapisan memakai tarifnya).
- Klik perjanjian untuk melihat rebate berjalan per pelanggan s.d. tanggal: penjualan, tarif, hak rebate, yang sudah
  dibayarkan, dan sisa yang perlu dibayarkan, plus kekurangan menuju tingkat berikutnya. Retur dalam masa berlaku
  mengurangi penjualan.
- Selesaikan rebate (butuh kapabilitas posting rebate & komisi): jurnal Rebate Penjualan (debit) / Uang Muka
  Pelanggan (kredit) dan kredit pelanggan baru yang bisa dipakai di invoice berikutnya atau dikembalikan. Perhitungannya
  kumulatif, jadi penyelesaian berikutnya hanya membayar selisihnya. PPN keluaran tidak dikoreksi.
- Membatalkan penyelesaian butuh alasan dan ditolak bila kredit rebatenya sudah dipakai atau dikembalikan. Setelah ada
  penyelesaian, pelanggan, cakupan barang, dasar, cara hitung, dan tanggal mulai perjanjian dikunci.
- Sales: daftar sales/agen dengan mitra penerima komisi. Sales bawaan pelanggan mengisi Sales Order otomatis; sales
  sebuah invoice = sales di invoice → sales Sales Order asal → sales bawaan pelanggan. Ganti sales invoice di detail
  invoice selama komisinya belum dihitung.
- Aturan komisi: tarif per sales (atau semua sales) × pelanggan/grup × barang/grup, dengan masa berlaku. Aturan khusus
  sales didahulukan, lalu yang paling spesifik, lalu tarif terbesar.
- Tab Komisi: pratinjau komisi s.d. tanggal per sales, lalu Posting komisi: jurnal Beban Komisi (debit) / Hutang Komisi
  (kredit, per mitra sales). Dasar komisi diatur di Sales & aturan → Pengaturan: invoice terbit, atau invoice lunas.
- Tarif dan sales baris invoice dikunci sejak komisinya pertama kali dihitung. Retur atau invoice yang dibatalkan
  menjadi koreksi pada perhitungan berikutnya. Membatalkan perhitungan komisi membalik jurnalnya. Bayar komisi lewat
  transaksi kas/bank ke akun hutang komisi.

## Jadwal kirim
- Menu: Penjualan → Jadwal Kirim. Dua tab: Rencana kirim dan Ketepatan kirim.
- Tiap baris barang Sales Order punya jadwal kirim: tanggal rencana × kuantitas. Tanpa pengaturan, seluruh kuantitas
  dijadwalkan pada tanggal kirim SO (tanpa tanggal bila kosong). Baris jasa tidak punya jadwal kirim.
- Atur di detail Sales Order → bagian Jadwal kirim → Atur jadwal kirim: pecah baris ke beberapa tanggal (total harus
  sama dengan kuantitas pesanan, tanggal tidak boleh sebelum tanggal SO), atau pakai Bagi rata (jumlah kiriman, kiriman
  pertama, tiap minggu / 2 minggu / bulan). Bisa diubah selama SO masih Draft, Submitted, atau Sebagian Terkirim.
  Setelah SO disubmit, alasan perubahan wajib diisi dan tercatat di riwayat perubahan jadwal.
- Mengedit SO Draft tetap membawa jadwalnya; bila kuantitas baris berubah, jadwal terakhir ditambah atau jadwal paling
  akhir dikurangi.
- Kuantitas terkirim (Surat Jalan yang tidak batal) dihitung untuk jadwal paling awal lebih dulu. Jadwal yang lengkap
  mencatat tanggal dan nomor Surat Jalan yang melengkapinya; membatalkan Surat Jalan menghitung ulang semuanya.
- Status jadwal per hari ini: Terlambat (lewat tanggal rencana dan belum terkirim penuh), Hari ini, 7 hari ke depan,
  Akan datang, Tanpa tanggal, dan Terkirim (tepat waktu, atau terlambat sekian hari).
- Tab Rencana kirim: semua jadwal terbuka dari SO yang sudah disubmit, urut tanggal rencana, dengan filter status,
  tanggal, pelanggan, dan pencarian. Kolom Stok membagikan stok saat ini (semua gudang) ke jadwal paling awal lebih
  dulu; "Kurang" berarti stok saat ini tidak cukup untuk jadwal itu (barang yang belum diterima tidak dihitung). Klik
  baris untuk membuka Sales Order-nya.
- Membuat Surat Jalan dari SO: tombol Isi sesuai jadwal mengisi kuantitas dengan sisa jadwal yang jatuh tempo sampai
  tanggal Surat Jalan.
- Tab Ketepatan kirim: jadwal bertanggal rencana dalam periode; tepat waktu bila terkirim penuh paling lambat tanggal
  rencana ditambah toleransi (0–30 hari). Persentase tepat waktu = tepat / (tepat + terlambat + belum terkirim yang
  sudah lewat). Ada rincian per bulan, per pelanggan, dan daftar jadwal terlambat.
- Melihat Jadwal Kirim cukup hak lihat Sales Order atau Surat Jalan; mengubah jadwal butuh hak ubah Sales Order.

## Surat Jalan (Delivery Order)
- Menu: Penjualan → Surat Jalan. Dokumen pengiriman fisik; stok keluar saat surat jalan disimpan.
- Surat jalan tidak mencatat rupiah; invoice menyusul setelah pengiriman.
- Saat dibuat dari SO, baris diisi dari sisa SO (atau sesuai jadwal kirim lewat Isi sesuai jadwal) dan status SO
  diperbarui otomatis.
- Membatalkan surat jalan mengembalikan stok ke gudang asal (tercatat di jejak audit).
- Surat Jalan Sementara (SJS): dipakai bila barang harus dikirim sebelum produksi diinput. SJS tidak memotong stok,
  tanpa jurnal, dan tidak bisa diinvoice; tautkan ke surat jalan resmi setelah produksi selesai.
- Langkah berikutnya: buat Invoice Penjualan dari surat jalan yang belum difakturkan.

## Invoice Penjualan
- Menu: Penjualan → Invoice Penjualan. Mengelola tagihan dan piutang customer.
- Status: Draft → Submitted → Dibayar Sebagian (PartiallyPaid) → Lunas (Paid); invoice yang lewat jatuh tempo
  berstatus Overdue.
- PPN dan PPh diatur per baris item. Customer berstatus WAPU (memungut PPN sendiri, mis. BUMN/instansi) otomatis
  dibuat tanpa PPN.
- Nomor referensi customer (PO customer) dicetak di invoice.
- Membatalkan invoice membalik semua jurnal, stok, dan saldo terkait. Invoice yang sudah punya pembayaran atau
  alokasi uang muka harus dibatalkan pembayarannya dulu.
- Langkah berikutnya: tagih customer, lalu catat penerimaan pembayaran di Kas & Bank → Transaksi Kas & Bank
  (penerimaan atas invoice). Pantau piutang di Laporan → Umur Piutang dan Jadwal Piutang.

## Retur Penjualan
- Menu: Penjualan → Retur Penjualan. Mengembalikan barang/nilai dari invoice penjualan (nota kredit).
- Pilih invoice, lalu isi qty barang yang dikembalikan. Stok dan jurnal dibalik; tindakan tidak dapat diurungkan.

## Uang Muka Customer (Deposit)
- Menu: Penjualan → Uang Muka Customer. Mencatat uang muka yang diterima dari customer, lalu dialokasikan ke
  invoice. Membatalkan alokasi mengembalikan saldo deposit dan menambah lagi sisa tagihan invoice.
- Deposit saldo awal (uang sudah diterima sebelum sistem dipakai) dicatat tanpa memengaruhi kas, dengan lawan
  Ekuitas Saldo Awal.
