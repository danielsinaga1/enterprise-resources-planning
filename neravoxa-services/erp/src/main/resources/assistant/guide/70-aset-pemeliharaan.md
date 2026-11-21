# Panduan Aset & Pemeliharaan (EAM)

## Ringkasan dan Daftar Aset
- Ringkasan: aset tetap, kondisi aset, dan pekerjaan pemeliharaan yang masih aktif.
- Daftar Aset: registri aset fisik perusahaan (kendaraan, gedung, peralatan, perangkat IT) beserta foto, QR, dokumen,
  status (Aktif, Dalam Perbaikan, Pensiun, Hilang), dan kondisi. Kode aset dibuat otomatis dari kategori dan cabang
  bila dikosongkan. Cetak QR dan tempel di aset; scan dengan HP untuk melihat data aset.
- Satu aset EAM bisa ditautkan ke satu aset tetap di Akuntansi agar nilai bukunya tampil.

## Kendaraan dan Laporan Armada
- Kendaraan: data kendaraan, driver, pajak tahunan/STNK 5 tahunan/KIR, asuransi, BBM, servis, ban & oli, inspeksi
  (hasil Baik, Perlu Perhatian, Tidak Layak), dan insiden. Daftarkan aset berkategori Kendaraan agar muncul di sini.
- Jatuh tempo pajak dan polis ditandai bila sudah lewat atau kurang dari 30 hari.
- Pengajuan servis atau pajak kendaraan menunggu persetujuan sebelum dikerjakan.
- Laporan Armada: biaya kepemilikan per kendaraan, tren bulanan, kendaraan terboros, dan kepatuhan dokumen.

## Gedung & Sewa, Peralatan & Kalibrasi
- Gedung & Sewa: data properti, sertifikat, dan kontrak sewa (sewa masuk atau sewa keluar) beserta masa berlakunya.
- Peralatan & Kalibrasi: alat ukur & timbang, jatuh tempo kalibrasi (tanggal kalibrasi terakhir + interval), dan
  riwayat sertifikat kalibrasi.

## Pemeliharaan
- Work order (WO) perbaikan/perawatan per aset: Open → Ditugaskan → Dikerjakan → Selesai → Ditutup (atau Dibatalkan).
  Item checklist bertanda Wajib harus dicentang Selesai sebelum WO bisa diselesaikan.
- Jadwal perawatan preventif per aset berdasarkan hari kalender, jam operasi, atau kilometer (Pemeliharaan → tab
  Jadwal Preventif). Jatuh tempo bergulir otomatis saat WO terkait selesai: tanggal dari interval hari, km dari
  odometer terakhir kendaraan + interval km, jam dari hour meter terakhir + interval jam (kosongkan "Km/Jam jatuh
  tempo berikutnya" agar dihitung otomatis).
- Jam operasi mesin (hour meter): di tab Jadwal Preventif, menu baris jadwal ber-interval jam → "Catat jam meter"
  (angka meter, tanggal, catatan; ada riwayat dan tombol hapus untuk salah input). Angka tidak boleh mundur dari
  pembacaan sebelumnya. Saat menyelesaikan WO, isi "Hour meter saat selesai" agar pembacaan tercatat dan jam jatuh
  tempo jadwal digulir dari angka itu. Tanpa pembacaan meter, jadwal jam memakai tanggal.
- Jadwal dianggap terlambat bila tanggalnya lewat, odometer sudah mencapai km jatuh tempo, atau hour meter sudah
  mencapai jam jatuh tempo; segera jatuh tempo bila tinggal ≤ 7 hari, ≤ 500 km, atau ≤ 50 jam. Setiap pagi (07.00) pemegang izin Pemeliharaan (edit) mendapat notifikasi
  "Maintenance Terlambat/Segera Jatuh Tempo" untuk jadwal yang belum punya WO aktif.
- WO preventif tidak dibuat otomatis: buka tab Jadwal Preventif, pilih jadwal yang jatuh tempo, lalu "Buat WO dari
  jadwal". Odometer diperbarui dari log servis, BBM, oli, dan inspeksi kendaraan.

## Izin kerja (PTW) dan isolasi energi (LOTO)
- Menu: Pemeliharaan → tab Izin kerja. Izin kerja untuk pekerjaan berisiko: pekerjaan panas (las, potong, gerinda),
  ruang terbatas, kelistrikan, bekerja di ketinggian, penggalian, atau umum. Langkah pengamanan bawaan per jenis
  pekerjaan ditambahkan otomatis; bisa ditambah langkah sendiri.
- Izin dibuat sebagai Draft untuk work order (atau aset/lokasi tanpa WO), dengan masa berlaku paling lama 7 hari
  (termasuk perpanjangan), penanggung jawab pelaksana, kontraktor, dan titik isolasi energi.
- Sebelum terbit: semua langkah pengamanan wajib dicentang, setiap titik isolasi dipasang (nomor gembok/tag) lalu
  diverifikasi energi nol, dan untuk pekerjaan panas atau ruang terbatas uji gas terakhir harus lulus dan paling lama
  4 jam: O2 19,5–23,5%, LEL di bawah 10%, H2S di bawah 10 ppm, CO di bawah 25 ppm. Detail izin menampilkan daftar
  syarat yang belum terpenuhi.
- Menerbitkan, melanjutkan, memperpanjang, menutup, dan membatalkan izin yang sudah terbit butuh hak "Terbitkan ...
  izin kerja (PTW)" (atur di Manajemen Role). Pelaksana dan teknisi WO diberi notifikasi saat izin terbit.
- Selama pekerjaan: isolasi tidak boleh dilepas. Siapa pun yang berhak ubah bisa menangguhkan izin (wajib alasan);
  uji gas yang gagal saat izin aktif otomatis menangguhkan izin. Melanjutkan memeriksa ulang semua syarat.
- Selesai: Serahkan kembali (pekerjaan selesai, area aman) → lepas setiap isolasi → Tutup izin. Izin tidak bisa
  ditutup atau dibatalkan selama masih ada isolasi terpasang.
- Work order: sakelar "Wajib izin kerja" di detail WO (otomatis aktif saat izin dibuat untuk WO itu). WO yang wajib
  izin atau punya izin hanya bisa dimulai bila semua izinnya terbit dan berlaku saat itu, dan tidak bisa ditutup atau
  dibatalkan selama izinnya belum ditutup/dibatalkan.

## Pemantauan kondisi mesin
- Menu: Pemeliharaan → tab Kondisi mesin. Titik pemantauan per aset: getaran, suhu, tekanan, arus listrik, ketebalan,
  analisis oli, atau lainnya, dengan satuan, batas waspada dan alarm (bawah/atas), dan interval baca (hari).
- Status pembacaan dihitung saat dicatat: Alarm bila sama atau melewati batas alarm, Waspada bila sama atau melewati
  batas waspada, selain itu Normal. Titik terlambat dibaca bila pembacaan terakhir lebih lama dari intervalnya.
- Alarm pada pembacaan terbaru membuat work order korektif otomatis (bila diaktifkan di titiknya) selama belum ada WO
  terbuka dari titik itu; tenggat: mendesak hari ini, tinggi +1 hari, sedang +3 hari. Pemegang hak ubah Pemeliharaan
  diberi notifikasi "Kondisi Mesin Alarm".
- Detail titik menampilkan grafik tren dengan garis batas, form catat pembacaan, dan riwayat pembacaan. Pembacaan yang
  sudah membuat WO tidak bisa dihapus; titik yang sudah punya pembacaan cukup dinonaktifkan.

## Notifikasi Aset & Pemeliharaan
- Langsung saat kejadian: teknisi diberi tahu ketika WO ditugaskan kepadanya; pelapor dan yang menugaskan diberi tahu
  ketika teknisi menandai WO selesai (lalu WO perlu ditutup); pemegang izin edit Permintaan Barang diberi tahu ketika
  MR diajukan; pengaju MR diberi tahu ketika MR disetujui atau ditolak (beserta alasannya).
- Pemeriksaan harian 07.00: WO yang melewati tenggat (ke teknisi + pemegang izin Pemeliharaan edit), kalibrasi alat
  ≤ 30 hari lagi atau terlambat (izin Peralatan edit), dokumen yang kedaluwarsa ≤ 30 hari lagi atau sudah lewat
  (izin Dokumen edit), dan kontrak sewa yang berakhir ≤ 60 hari lagi (izin Gedung edit). Pengingat ini dikirim sekali
  per keadaan (segera / lewat); bila tanggalnya diperbarui, pengingat baru dikirim lagi.
- Klik notifikasi untuk langsung membuka WO, MR, atau dokumen terkait.

## Permintaan Barang dan Inventaris Kantor
- Permintaan Barang (MR): permintaan sparepart/barang dari work order atau permintaan mandiri. Disimpan sebagai Draf,
  diajukan untuk persetujuan, lalu dipenuhi sampai barang masuk stok.
- Inventaris Kantor: ATK, sparepart, dan perlengkapan kantor. Stok awal dicatat lewat Catat Pergerakan (tipe Masuk)
  atau stok opname inventaris.

## Dokumen & Sertifikat dan Data Induk Aset
- Dokumen & Sertifikat: izin, sertifikat, STNK, polis, dan dokumen legal lain beserta riwayat versi dan masa berlaku.
- Data Induk Aset: kategori aset, cabang, cost center, lokasi, dan tipe dokumen untuk modul ini.
- Tagihan EAM yang disetujui dapat diteruskan ke Keuangan (tab Tagihan EAM di Pengajuan Pembayaran) untuk dibuatkan
  jurnal atau Invoice Pembelian.
