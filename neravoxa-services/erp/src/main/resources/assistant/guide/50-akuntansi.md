# Panduan Akuntansi

## Bagan Akun (COA)
- Menu: Akuntansi → Bagan Akun. Struktur chart of accounts beserta saldo setiap akun.
- Akun grup hanya mengelompokkan sub-akun; transaksi dicatat ke akun detail. Akun nonaktif tidak muncul di pilihan.
- Akun hanya bisa dihapus bila tidak punya sub-akun, tidak punya transaksi, dan saldonya nol. Akun yang dipetakan di
  Akun Sistem tidak dapat dihapus.
- Saldo awal diisi lewat dialog saldo awal (format Indonesia: titik ribuan, koma desimal); jurnal saldo awal dibuat
  otomatis terhadap Ekuitas Saldo Awal. Bagan akun juga bisa diimpor dari Excel.

## Jurnal Umum
- Menu: Akuntansi → Jurnal Umum. Jurnal manual dan jurnal otomatis dari modul lain.
- Membatalkan jurnal mengembalikan saldo akun terkait dan tidak dapat diurungkan.

## Akun Sistem
- Pengaturan → Akun Sistem memetakan akun COA yang dipakai otomatis untuk posting: kas & bank, piutang & hutang,
  persediaan & HPP, pendapatan, pajak, aset tetap, administrasi bank, akrual, dan selisih kurs.
- Pemetaan wajib yang belum lengkap menyebabkan posting otomatis gagal; lengkapi sebelum bertransaksi.

## Tahun Buku dan tutup buku
- Pengaturan → Tahun Buku. Transaksi hanya bisa dicatat di tahun buku yang terbuka dan mencakup tanggal transaksi.
- Tutup buku membuat jurnal penutup (laba dipindahkan ke laba ditahan); buka kembali menghapusnya. Keduanya butuh hak
  pembatalan dokumen.

## Aset Tetap
- Menu: Akuntansi → Aset Tetap. Daftar aset tetap, jadwal penyusutan garis lurus per bulan (dibuat otomatis setelah
  tanggal perolehan), dan posting penyusutan bulanan ke jurnal.
- Tab Posting Penyusutan memposting semua jadwal aset aktif yang jatuh di bulan terpilih sekaligus (satu jurnal per aset).
- Setelah diposting, hanya nama, kategori, keterangan, dan aset EAM terkait yang bisa diubah; koreksi nominal dilakukan
  dengan melepas aset lama lalu membuat aset baru.
- Melepas (dispose) aset menghentikan penyusutannya per hari ini.

## Persetujuan
- Menu: Akuntansi → Persetujuan. Meninjau pengajuan dokumen yang menunggu keputusan dan mengatur batas nominal yang
  wajib disetujui.
- Tanpa aturan, dokumen langsung diproses. Dokumen dengan nominal sama atau di atas batas harus disetujui dulu.
- Approver dapat Setujui, Tolak (permanen; staf perlu mengajukan baru), atau Minta Revisi (staf memperbaiki lalu
  mengajukan ulang).

## Pajak
- Pengaturan → Pajak: tarif PPN, PPh, dan pajak lain. Pajak nonaktif tidak muncul di transaksi baru.
- Laporan → Laporan Pajak merangkum PPN dan PPh dari transaksi invoice.

## Modul Pajak (faktur pajak, bukti potong, Masa PPN)
- Menu: Akuntansi → Pajak. Tab: Faktur Keluaran, Faktur Masukan, Bukti Potong PPh, Masa PPN, Master.
- Master → Perusahaan: tandai PKP, isi NPWP (15/16 digit; 15 digit otomatis diberi awalan 0), NITKU 22 digit (kosong =
  NPWP + 000000), tarif PPN undang-undang (12). Tanpa ini berkas Coretax tidak bisa diekspor.
- Master → Mitra: identitas pajak pelanggan/pemasok (NPWP, atau NIK/paspor untuk non-NPWP), NITKU, alamat pajak, kode
  transaksi default, jenis PPh default pemasok. Master → Jenis PPh: kode objek pajak, pasal, tarif, akun hutang PPh.
  Master → Kode satuan & Kode barang/jasa: pemetaan ke kode Coretax (UM.xxxx dan kode barang 6 digit).
- Faktur Keluaran: Buat dari invoice → pilih invoice penjualan ber-PPN → faktur Draft (data pembeli & baris disalin).
  Baris bertarif 11% saat tarif undang-undang 12% diekspor sebagai DPP nilai lain (11/12 DPP, kode transaksi 04).
  Ekspor XML → unggah di Coretax (e-Faktur → Impor) → setelah disetujui, catat nomor faktur (status Disetujui DJP).
  Koreksi setelah ekspor mengembalikan faktur ke Draft. Invoice yang fakturnya sudah disetujui DJP tidak bisa dibatalkan
  sebelum fakturnya ditandai batal; faktur Draft/diekspor ikut batal bersama invoice.
- Faktur Masukan: catat faktur pajak pemasok (dari invoice pembelian ber-PPN atau lepas), lampirkan berkasnya, lalu
  Kreditkan pada masa faktur s.d. 3 masa berikutnya, atau Tidak dikreditkan.
- Mode PKP pembelian (Master → Perusahaan → "Bukukan PPN Masukan & PPh pembelian terpisah"): invoice pembelian baru
  membukukan PPN ke PPN Masukan (1.5.3) dan PPh yang dipotong ke Hutang PPh (akun jenis PPh pemasok atau 2.2.2), bukan
  ke harga pokok. Wajib aktif sebelum PPN Masukan bisa diselesaikan di Masa PPN.
- Bukti Potong PPh: "Kita memotong" dibuat dari invoice pembelian ber-PPh (satu per tarif) → Ekspor XML BPPU → unggah
  di Coretax (e-Bupot) → catat nomor bukti potong. "Dipotong pelanggan" dibuat dari invoice penjualan ber-PPh → tandai
  bukti diterima. Bukti potong yang sudah terbit menahan pembatalan invoice pembelian.
- Masa PPN: pilih masa → periksa peringatan (invoice tanpa faktur, faktur belum disetujui, faktur masukan belum
  diputuskan) → Posting penyelesaian: DR PPN Keluaran, CR PPN Masukan dikreditkan, selisih ke PPN Kurang/(Lebih) Bayar
  (2.2.7). Lebih bayar terbawa ke masa berikutnya. Setoran ke kas negara dicatat lewat Kas & Bank ke akun 2.2.7. Faktur
  masukan yang dikreditkan pada masa yang sudah diselesaikan terkunci; batalkan penyelesaian (masa terakhir dulu) untuk
  mengubahnya. Rekap dokumen masa bisa diunduh sebagai CSV untuk SPT Masa.

## Pusat Biaya & Anggaran
- Menu: Akuntansi → Pusat Biaya & Anggaran. Tab: Laba rugi per pusat biaya, Alokasi jurnal, Anggaran, Pengaturan.
- Pusat biaya sama dengan yang dipakai Aset & Pemeliharaan dan Pengajuan Pembayaran (kode, nama, cabang).
- Baris jurnal pendapatan/beban diberi pusat biaya lewat: aturan akun di tab Pengaturan (baris baru otomatis), pilihan
  pusat biaya per baris di form Jurnal Umum, atau alokasi massal di tab Alokasi jurnal (centang baris → pilih pusat biaya).
- Laba rugi per pusat biaya memakai jurnal yang sudah diposting; kolom "Belum dialokasi" berisi baris tanpa pusat biaya.
- Anggaran per tahun fiskal: baris akun pendapatan/beban × (opsional) pusat biaya × bulan; isi nilai setahun lalu Ratakan.
  Draf bisa diubah; Setujui (kapabilitas putuskan pengajuan) mengunci; Buka kembali untuk mengubah. Bisa disalin dari
  anggaran lain. Anggaran vs realisasi s.d. bulan tertentu: merah bila beban melampaui anggaran atau pendapatan di bawah target.

## Valas & Kurs
- Menu: Akuntansi → Valas & Kurs. Tab: Kurs, Dokumen valas, Revaluasi. Ubah butuh hak ubah Jurnal; pelunasan juga hak
  ubah Transaksi Bank/Kas.
- Kurs: nilai Rupiah untuk 1 unit valas per tanggal (sumber Manual, Kurs BI/JISDOR, atau Kurs pajak KMK). Kurs yang dipakai
  adalah kurs terakhir sampai tanggal transaksi; mengisi ulang mata uang & tanggal yang sama menimpa kurs lama.
- Dokumen valas: buat invoice penjualan/pembelian seperti biasa dalam Rupiah, lalu Tandai invoice valas (hanya yang belum
  dibayar). Kurs dokumen diambil dari tabel kurs per tanggal invoice, bisa diisi manual, atau dihitung dari total valas di
  dokumen. Sisa valas = sisa Rupiah ÷ kurs dokumen.
- Pelunasan: buka dokumen → isi jumlah valas (kosong = seluruh sisa), kurs bayar (bawaan kurs tabel hari itu), dan akun kas/bank.
  Sistem membuat pembayaran biasa senilai jumlah × kurs dokumen yang dialokasikan ke invoice itu lebih dulu, lalu jurnal
  selisih kurs terealisasi (akun 8.4) antara kurs bayar dan kurs dokumen. Piutang: kurs bayar lebih tinggi = laba.
  Hutang: kurs bayar lebih tinggi = rugi.
- Revaluasi: pilih periode (bawaan bulan lalu) → pratinjau sisa valas × kurs penutup (kurs terakhir sampai akhir bulan) →
  Posting. Selisih dicatat ke Penyesuaian Kurs Piutang (1.2.9) / Penyesuaian Kurs Hutang (2.1.9) lawan laba/rugi kurs belum
  terealisasi (8.5), dan dibalik otomatis tanggal 1 bulan berikutnya. Satu periode hanya bisa sekali; mata uang tanpa kurs
  penutup menahan posting.
- Tanda valas bisa dihapus selama belum ada pelunasan dan belum ikut revaluasi.
