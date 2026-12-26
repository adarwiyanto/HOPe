# HOPe Android

Modul `:pos` menjalankan POS native Compose dengan Room dan WorkManager memakai paket `id.my.hopenoodles.hopepos`. Modul `:launcher` memakai paket `id.my.hopenoodles.launcher` untuk Home dan Device Owner yang sudah ada. Cetak POS memakai formatter dan koneksi Bluetooth dari project print bridge.

## Build dan pembaruan

Gunakan JDK 17, Android SDK 35, Build Tools 34.0.0 dan Android Platform Tools. Dari direktori ini jalankan:

```powershell
.\gradlew.bat :launcher:assembleDebug :pos:assembleDebug :pos:assembleDebugAndroidTest
adb devices -l
```

Versi POS ini menggunakan `versionCode=6`. Untuk upgrade gunakan package ID dan signer yang sama, lalu instal in-place dengan `adb -d install --no-streaming -r <apk>` pada tablet uji. Migrasi Room 1 → 2 mempertahankan riwayat penjualan, baris historis, antrean cetak, dan outbox. Migrasi menghapus katalog pilot dan draft dari mode demo. Kasir masuk ulang untuk menyiapkan katalog resmi.

Build standar mengakses `https://hopenoodles.my.id`. Untuk uji staging, build **debug** menerima flag `-PhopePosStagingUrl=https://host-staging`. Distribusi operasional menggunakan build standar dengan signing release yang dikelola secara privat.

## Operasi

1. Ambil ID perangkat dari **Aktivasi Kasir** dan daftarkan perangkat, cabang dan pengguna pada konfigurasi privat website. Masuk dengan akun HOPe. Kasir dapat bertransaksi setelah sinkronisasi awal selesai. Waktu perangkat mengikuti waktu otomatis.
2. Katalog, kategori, estimasi stok, BOM, daftar pesanan, dan reward memakai data lokal hasil sync website. Gambar resmi tersimpan di direktori aplikasi berdasarkan versi gambar. Background sync berjalan sekitar setiap 15 menit sesuai penjadwalan Android dan dipicu lagi ketika jaringan kembali, POS dibuka, atau kasir meminta sinkronisasi.
3. Checkout tunai dan QRIS menyimpan transaksi, item, UUID, dan antrean cetak dalam transaksi Room. Bukti QRIS menggunakan JPG atau PNG, maksimal 2 MB, dan disimpan di direktori privat sebelum checkout. Waktu serta nominal asli tetap tersedia pada struk dan riwayat meski pengiriman tertunda.
4. Pesanan online dapat dimuat dari snapshot pending. Produk mengikuti harga katalog POS yang dilihat sebelum bayar. Website memeriksa versi pesanan saat pengiriman. Pilih reward dari keranjang pesanan. Poin diperiksa kembali oleh website ketika transaksi diposting.
5. Periksa **Riwayat** untuk konflik dan status koreksi. Revisi jumlah dan retur hanya tersedia untuk transaksi tersinkron dan akun yang punya izin penjualan. Rekap per tanggal WIB menampilkan transaksi perangkat serta angka website yang terakhir diterima.
6. Untuk printer, pasangkan via pengaturan Android, beri izin Bluetooth, lalu pilih printer dan mode pemotong dari **Pengaturan** POS. Periksa struk fisik jika status pengiriman cetak tidak pasti.

## Regression test

```powershell
node --test .\pos\tests\room_migration.test.cjs
.\gradlew.bat :pos:connectedDebugAndroidTest
```

Tes Node memerlukan `node:sqlite`. Instrumentation menguji migrasi Room dan transaksi lokal setelah database dibuka ulang. Gunakan tablet staging untuk uji putus jaringan → transaksi → restart → reconnect dan bandingkan UUID serta rekap server. Prosedur backend, smoke test WebView, dan urutan deployment ada di `../../docs/pos-android-offline.md`.
