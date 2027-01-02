# Panduan Laporan dan Pengaturan

## Laporan
Menu Laporan → Semua Laporan berisi:
- Laporan Harian.
- Laporan keuangan: Laba Rugi, Neraca, Arus Kas, Neraca Saldo, dan Buku Besar.
- Piutang & hutang: Umur Piutang, Umur Utang, Jadwal Piutang (per jatuh tempo dan status penagihan), Jadwal Utang
  (per jatuh tempo, status, dan prioritas pembayaran).
- Pajak: Laporan Pajak (ringkasan PPN dan PPh dari invoice).
- Produk & produksi: HPP per Produk, Profitabilitas per SKU, Modal Produksi per Periode, Laporan OEE.
- Pembelian: PO Outstanding (sisa PO yang belum diterima per item) dan Kinerja Supplier (ketepatan kirim, lead time,
  fill rate, selisih harga).
Laporan bisa dicetak atau diekspor. Klik saldo akun di laporan untuk melihat rincian transaksinya.

## Pengaturan ERP
Menu Sistem → Pengaturan:
- Profil Perusahaan: identitas, logo (varian terang & gelap), rekening bank di invoice, dan format invoice PDF.
- Tahun Buku: periode akuntansi serta tutup/buka kembali tahun buku.
- Pajak: tarif PPN, PPh, dan pajak lain.
- Akun Sistem: pemetaan akun COA untuk posting otomatis.
- Jenis Pengajuan: jenis Pengajuan Pembayaran (reimbursement, uang muka, perjalanan dinas, dan lainnya).
- Peran & Hak Akses: izin Lihat/Ubah per modul dan hak khusus untuk setiap peran platform.
- Tampilan: tema terang/gelap, tingkat animasi, dan bahasa.
- Asisten AI: status asisten dan basis pengetahuan (unggah SOP, kebijakan, atau manual perusahaan dalam PDF, DOCX,
  TXT, MD, atau CSV agar asisten bisa menjawab berdasarkan dokumen tersebut).

## Pengguna, audit, dan pemeriksaan sistem
- Manajemen Pengguna (ERP): pengguna ERP berasal dari akun platform. Atur status akses ERP, atasan langsung (yang
  menyetujui Pengajuan Pembayaran bawahannya sebelum Keuangan), dan bahasa. Identitas, kata sandi, dan peran diubah di
  Pengaturan platform lalu disinkronkan otomatis.
- Jejak Audit: riwayat perubahan data dan aktivitas pengguna.
- Pemeriksaan Sistem: memeriksa konsistensi data (neraca seimbang, data yatim) dan kesiapan konfigurasi.

## Dokumen Terkendali dan revisi dokumen
- Menu: Data Induk → Dokumen Terkendali. Untuk SOP, instruksi kerja, gambar teknik, spesifikasi, formulir, dan kebijakan.
  Nomor otomatis DOK-YYYYMM-NNNN atau kode sendiri (unik); revisi berhuruf (A, B, C) atau berangka (0, 1, 2).
- Dokumen baru langsung punya revisi pertama Draft. Unggah berkas (PDF atau gambar, maks. 20 MB), isi ringkasan perubahan
  (wajib mulai revisi kedua), lalu Ajukan ke pemeriksa: pilih satu atau lebih pengguna yang punya akses Dokumen Terkendali,
  bukan diri sendiri. Pemeriksa mendapat notifikasi.
- Semua pemeriksa harus Setujui; satu Tolak (catatan wajib) mengembalikan revisi ke Draft dan putaran berikutnya dimulai
  saat diajukan ulang. Pengaju atau pemilik bisa Tarik revisi yang sedang diperiksa. Pemeriksa cukup punya hak lihat.
- Revisi yang disetujui dirilis oleh pemegang hak rilis dokumen (kapabilitas document.release) dengan tanggal berlaku;
  revisi yang berlaku sebelumnya menjadi Diganti. Revisi baru dibuat dari dokumen yang sudah dirilis (bisa menyalin
  berkas revisi berlaku); hanya satu revisi yang dikerjakan sekaligus.
- Tinjauan berkala: isi interval bulan; jatuh tempo dihitung dari tanggal berlaku. "Tinjau tanpa perubahan" mencatat
  tinjauan dan memajukan jatuh temponya. Filter Jatuh tempo tinjauan menampilkan dokumen yang perlu ditinjau.
- Objek terkait: tautkan dokumen ke barang, aset, proyek, kontrak pembelian, atau mitra.
- Nyatakan usang (dengan alasan) bila dokumen tidak dipakai lagi; dokumen yang belum pernah diajukan bisa dihapus.

## Pertanyaan umum
- Transaksi ditolak karena tahun buku: buat atau buka tahun buku yang mencakup tanggal transaksi.
- Menu tidak muncul: peran Anda belum punya izin Lihat untuk modul tersebut.
- Dokumen tertahan "Menunggu Persetujuan": nilainya melewati batas aturan; approver memutuskannya di Persetujuan.
- Jurnal otomatis gagal: periksa pemetaan wajib di Pengaturan → Akun Sistem.
