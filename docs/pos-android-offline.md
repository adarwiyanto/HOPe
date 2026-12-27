# Integrasi HOPe POS Android offline-first

## Baseline audit

Pembanding GitHub `adarwiyanto/HOPe/main` cocok dengan `HEAD` lokal di `829d19ca1f86e974c79592f85dca2412412a0138` saat audit. Basis Android native ada di `android/hope-android`. Salinan website di `D:\File Programs\hope` masih di `e1d3c42` dan memuat print bridge lama. Patch memakai source aktif di `D:\Github\HOPe` beserta perubahan pilot yang sudah ada di sana.

Dump `adey8293_hope (1).sql` berisi struktur MariaDB 11.4. Kolom waktu penjualan adalah `sales.sold_at` dan relasi `sales.product_id` mengizinkan cascade dari penghapusan produk. `orders` memiliki status pending, processing, completed, cancelled tanpa kolom cabang. Web sebelumnya mengurangi poin saat reward masuk keranjang. Checkout bersama kini memeriksa dan memposting poin di transaksi database yang sama dengan penjualan.

## Kontrak aplikasi

Semua panggilan JSON menggunakan `POST /api/pos_android.php?action=<aksi>` lewat HTTPS. Panggilan terautentikasi memakai `Authorization: Bearer <token>` dan `X-POS-Device: <UUID>`. Hak akses POS dan cabang aktif diperiksa pada setiap permintaan. Grant berakhir sesuai konfigurasi privat. Masuk ulang dengan pengguna dan cabang semula dapat mengirim transaksi sah dari grant sebelumnya.

| Aksi | Fungsi |
| --- | --- |
| `login` | Memverifikasi akun, izin, dan enrolment perangkat. Mengembalikan grant dan scope kasir/cabang. |
| `initial` | Snapshot produk `show_on_pos=1`, kategori, stok cabang, BOM efektif, reward, pesanan pending, dan kebijakan. |
| `delta` | Mengambil perubahan setelah cursor, termasuk tombstone produk dan tanggal rekap cabang yang berubah. Bagian selain katalog dikirim utuh hanya ketika berubah. |
| `checkout` | Memvalidasi UUID, scope, waktu, harga, versi kebijakan, BOM dan data pesanan. Memposting satu grup item dengan `transaction_code` lewat engine checkout web. |
| `revise`, `return` | Memeriksa izin edit penjualan, cabang, dan versi aktif. UUID operasi yang dikirim ulang menghasilkan hasil yang sama. |
| `report` | Mengembalikan rekap cabang per tanggal WIB serta versi aktif transaksi Android untuk rekonsiliasi. |

Gambar memakai `upload_url()` dan URL `download.php` untuk file upload resmi. Upload melalui form produk menghasilkan nama file baru saat gambar diganti. Jika ada gambar lama yang perlu diperbarui, unggah ulang lewat form produk agar versi cache ikut berubah. Stok yang ditampilkan perangkat adalah estimasi dalam satuan dasar dari ledger terakhir dan antrean yang masih menunggu pengiriman.

`checkout` menyimpan nominal dalam satuan minor, yakni 100 per rupiah. QRIS dan GoFood memakai nominal yang diterima sama dengan total transaksi dan dapat dikirim sebagai JSON tanpa bukti foto. API masih menerima JSON di field multipart lama, dan foto tidak diperlukan untuk memproses transaksi. Android mencoba ulang konflik bukti QRIS dengan UUID dan JSON transaksi asli. Kode transaksi, UUID, waktu, dan nominal tetap sama pada retry. Simpan tabel grant untuk validasi waktu transaksi terdahulu dan tabel operasi untuk replay permanen. UUID yang sudah berhasil dengan payload berbeda menghasilkan `IDEMPOTENCY_CONFLICT`.

Pesanan pending tersedia secara global mengikuti schema website. Checkout memvalidasi versi dan jumlah minimum item pesanan, lalu menandai pesanan completed secara atomik. Checkout WebView yang sudah mengambil pesanan memakai status processing. Dua kasir bisa melihat snapshot pending yang sama saat offline, sehingga salah satu keranjang yang sudah dibayar dapat masuk rekonsiliasi `ORDER_CONFLICT`. Poin loyalty diterapkan pada pesanan sesuai aturan engine. Koreksi jumlah native memakai harga item dari versi aktif. Revisi yang terkait pesanan dan loyalty diteruskan ke penanganan di website. Retur mengikuti aturan website dengan menandai transaksi dan menguranginya dari rekap. Dampak stok dan poin pada retur mengikuti prosedur operasional website, yang belum punya posting pembalik untuk aksi retur.

## Deployment

1. Terapkan patch backend dan Android pada checkout bersih, lalu tinjau diff. Siapkan staging dengan baseline dump dan data sintetis. Jalankan rangkaian regresi di bawah.
2. Sebelum rollout setelah persetujuan, cadangkan database dan direktori upload website. Selesaikan keranjang pesanan WebView dengan reward yang sedang berjalan karena alur lama mungkin sudah mengurangi poin saat reward dipilih. Catat serta rekonsiliasi transaksi pilot yang masih antre bila ada.
3. Terapkan `db/updates_pos_android_offline.sql` dengan client MariaDB yang mendukung `DELIMITER`. Baseline target adalah MariaDB 11.4 seperti di dump. Akun migrasi memerlukan hak membuat prosedur, trigger, indeks, dan kolom. Migrasi dapat diterapkan ulang. Bila sistem sudah menjalankan migrasi pilot tunai, tabel grant dan operasi yang sama dipertahankan.
4. Pasang file PHP backend dari patch. Mulai dengan API Android dinonaktifkan. Uji login web, checkout WebView, print bridge, dan tutup kasir. Tombol **Nonaktifkan** menyembunyikan produk dari POS dan etalase, sementara trigger database menolak penghapusan fisik. Produk dapat ditayangkan kembali dari form edit dengan ID yang sama.
5. Aktifkan API di `config.php` privat. Dari **Admin → Perangkat POS Android**, daftarkan UUID tablet dan pilih cabangnya sebagai Owner. Mode **Semua pengguna internal aktif** mengizinkan checkout Android bagi akun internal dengan role aktif. Mode **Pengguna tertentu** memakai pilihan username dari menu dan memeriksa izin `pos:view` serta `pos:create`. Izin `sales:edit` tetap diperlukan untuk revisi dan retur. Entri lama di `config.php` tetap berlaku hingga perangkat disimpan melalui menu admin. Aturan perangkat disimpan di tabel `settings` yang sudah ada.

```php
'pos_android' => [
  'enabled' => true,
  'offline_seconds' => 28800,
  'sync_seconds' => 604800,
],
```

Angka masa berlaku grant di atas adalah contoh. `sync_seconds` harus lebih panjang daripada `offline_seconds`. Bila ada reverse proxy yang mengakhiri TLS, tambahkan `tls_proxy_ip` dengan alamat proxy yang dipercaya dan mintalah proxy menimpa `X-Forwarded-Proto`. Teruskan header `Authorization`. Website dan Android harus memakai origin HTTPS yang sama agar cache foto menerima URL resmi.

6. Build APK staging dan perbarui tablet in-place dengan signer yang sama. Masuk kembali, cocokkan nama/jumlah produk, kategori, harga, dan foto. Buat checkout tunai, QRIS, dan GoFood saat offline, cetak struk, restart aplikasi, sambungkan jaringan, periksa rekap dan status setiap UUID. Ulangi untuk pesanan, BOM, loyalty, revisi, dan retur. Lanjutkan rollout berbasis hasil staging dan persetujuan pemilik.
7. Untuk menghentikan penerimaan perangkat, nonaktifkan konfigurasi Android atau cabut enrolment tertentu. Pertahankan database aplikasi, tabel grant/operasi, dan upload sampai semua transaksi tertunda direkonsiliasi.

Android 2.0.3 memanggil `reconcile_sales` untuk mencocokkan struk lokal yang sudah diakui server. Retur dan penghapusan di website menghapus salinan transaksi lokal saat sinkron. Deploy perubahan PHP sebelum mengandalkan sinkronisasi ini. Fitur ini memakai skema penjualan dan Room yang sudah ada.

## Pengujian lokal

```powershell
php tests/pos_daily_report_test.php
node --test tests/pos_daily_report_bridge_test.cjs
pwsh -File tests/run_pos_android_fixture.ps1 -Dump "<dump-struktur>" -Php "<php.exe>" -MariaDbBin "<direktori-bin-mariadb>"
node --test android/hope-android/pos/tests/room_migration.test.cjs
```

Runner membuat database sekali pakai di loopback, memasang migrasi dua kali, dan memakai akun serta transaksi sintetis. Uji mencakup akses perangkat, delta katalog dan tombstone, stok dan BOM, loyalty, pesanan, QRIS tanpa foto, GoFood, replay, koreksi, dan laporan asli WIB. Untuk perangkat Android gunakan `:pos:connectedDebugAndroidTest` dan checklist staging pada langkah 6.
