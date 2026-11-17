# Panduan Pembelian

## Alur pembelian lengkap
Purchase Order → (persetujuan bila melewati batas) → Penerimaan Barang (STT/BPB) → Invoice Pembelian → Pembayaran ke supplier.

## Purchase Order (PO)
- Menu: Pembelian → Purchase Order. Pesanan pembelian ke supplier: PO Umum (tanpa supplier terikat) atau PO Khusus.
- PO tidak mengubah stok maupun jurnal. Gudang di PO dipakai sebagai gudang default saat membuat STT dari PO.
- Bila nilai PO sama dengan atau di atas batas aturan persetujuan, PO berstatus Menunggu Persetujuan (Draft dengan
  pengajuan Pending) sampai approver memutuskannya di halaman Persetujuan.
- PO yang ditolak tetap Draft dengan catatan penolakan: perbaiki draf lalu ajukan ulang.
- Kenaikan nilai PO yang melebihi batas persetujuan tidak bisa langsung disimpan; batalkan dan buat PO baru, atau
  turunkan nilainya.
- Langkah berikutnya setelah PO aktif (Submitted): catat Penerimaan Barang saat barang datang. Sisa PO yang belum
  diterima terlihat di Laporan → PO Outstanding.

## Penerimaan Barang (STT / BPB)
- Menu: Pembelian → Penerimaan Barang. Surat tanda terima barang fisik dari supplier.
- Stok bertambah saat STT dibuat dan hutang dicatat; harga aktual diinput saat Invoice Pembelian dibuat dari STT.
  Sementara harga belum ada, sistem memakai harga rata-rata item sebagai biaya provisional.
- Sejak 20 Mei 2026, stok masuk dari pembelian wajib lewat STT; invoice pembelian hanya berfungsi sebagai tagihan.
- Barang milik pelanggan (titipan untuk diproses/maklon): centang "Barang Titipan Pelanggan", pilih pelanggan pemilik
  barang dan (disarankan) Order Jasa Maklon-nya. Kuantitasnya masuk Stok Titipan, BUKAN stok/nilai persediaan sendiri,
  tanpa hutang, dan tidak bisa dijadikan Invoice Pembelian. Tagih ongkosnya dari halaman Jasa Maklon.
- Pembatalan STT yang membuat stok minus perlu alasan paksa (minimal 10 karakter) dan hak khusus.
- Langkah berikutnya: buat Invoice Pembelian dari STT saat tagihan supplier diterima.

## Invoice Pembelian
- Menu: Pembelian → Invoice Pembelian. Mengelola tagihan dan hutang ke supplier.
- Status: Draft → Submitted → Dibayar Sebagian → Lunas; Overdue bila lewat jatuh tempo.
- Selisih qty atau harga terhadap PO/STT yang melebihi toleransi ditandai, tetapi invoice tetap bisa disimpan.
- Riwayat harga beli terakhir item ditampilkan sebagai pembanding.
- Langkah berikutnya: bayar invoice sebelum jatuh tempo lewat Kas & Bank (pembayaran supplier). Pantau di Laporan →
  Umur Utang, Jadwal Utang, dan Kinerja Supplier.

## Uang Muka Supplier
- Menu: Pembelian → Uang Muka Supplier. Deposit yang dibayarkan ke supplier lalu dialokasikan ke invoice pembelian.
- Deposit saldo awal (uang sudah keluar sebelum sistem dipakai) dicatat tanpa memengaruhi kas, dengan lawan
  Ekuitas Saldo Awal.

## Permintaan Pembelian (SPP), otorisasi bertingkat, dan RFQ
- Menu: Pembelian → Permintaan Pembelian. Tab: SPP, Persetujuan, RFQ, Matriks Otorisasi.
- SPP (SPP-YYYYMM-NNNN): isi tanggal, dibutuhkan tanggal, bagian, gudang tujuan, keperluan, dan baris barang/jasa (item
  persediaan atau teks bebas, jumlah, satuan, perkiraan harga, pemasok usulan). Simpan draft atau Simpan & ajukan.
- Matriks Otorisasi (admin pengaturan): buat jabatan dan pemegangnya, lalu level: level n wajib bila total SPP ≥ batas
  nilainya, disetujui berurutan. Contoh L1 Kepala Bagian ≥ 0, L2 Manajer ≥ 10 jt, L3 Direktur ≥ 100 jt. Tanpa level,
  SPP langsung disetujui. Perubahan matriks berlaku untuk pengajuan berikutnya. Setiap level wajib punya pemegang selain
  pengaju, kalau tidak SPP tidak bisa diajukan.
- Persetujuan: tab Persetujuan berisi SPP yang menunggu keputusan Anda (sebagai pemegang jabatan atau pengganti) →
  Tinjau → Setujui / Tolak (alasan wajib, final) / Minta revisi (alasan wajib, SPP kembali Draft; diajukan ulang menjadi
  putaran baru). Pengaju tidak bisa menyetujui SPP sendiri. Notifikasi dikirim ke penyetuju level berikutnya dan ke pengaju.
- Pengganti: di tab Persetujuan, atur pengganti sementara (rentang tanggal) saat berhalangan; keputusannya tercatat
  "mewakili" Anda. Admin bisa mengatur pengganti untuk user lain dan mencabutnya.
- Memesan SPP yang disetujui: Buat PO (satu pemasok, pilih baris & jumlah ≤ sisa, harga, PPN, termin; PO dibuat sebagai
  draft atau langsung diajukan lewat modul PO) atau Buat RFQ (baris bersisa ke beberapa pemasok). Kuantitas dipesan & sisa
  per baris terlihat di detail SPP; PO yang dibatalkan/dihapus mengembalikan sisanya. Tutup SPP bila sisa tidak dibutuhkan.
- RFQ: Catat penawaran tiap pemasok (harga satuan per barang, PPN, waktu kirim, termin, masa berlaku) atau tandai menolak;
  harga terendah per barang ditandai hijau; pilih pemenang per baris atau Pilih termurah; Buat PO → satu PO per pemasok
  pemenang dengan harga & termin dari penawarannya.

## Pemasok Disetujui (ASL)
- Menu: Pembelian → Pemasok Disetujui. Daftar pemasok per barang dengan status Disetujui, Bersyarat, atau Diblokir,
  masa berlaku, kode barang di pemasok, dan lead time.
- Barang yang punya minimal satu baris ASL hanya boleh dibeli dari pemasok Disetujui/Bersyarat yang berlaku pada tanggal PO;
  barang lain bebas pemasok.
- Pengaturan pemeriksaan saat PO diajukan: Nonaktif, Peringatan (PO tetap diajukan), atau Tolak. Pemasok Bersyarat selalu
  boleh dengan peringatan; pemasok Diblokir wajib diberi alasan. Form PO menampilkan peringatan begitu pemasok & barang dipilih.
- PO draf tidak diperiksa sampai diajukan.
