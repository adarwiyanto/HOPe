# HOPe Android

Modul `:pos` menjalankan POS native Compose dengan Room dan WorkManager memakai paket `id.my.hopenoodles.hopepos`. Modul `:launcher` memakai paket `id.my.hopenoodles.launcher` untuk Home dan Device Owner yang sudah ada. Cetak POS memakai formatter dan koneksi Bluetooth dari project print bridge.

## Build dan pembaruan

Gunakan JDK 17, Android SDK 35, Build Tools 34.0.0 dan Android Platform Tools. Jalankan perintah berikut dari direktori ini.

```powershell
.\gradlew.bat :launcher:assembleDebug :launcher:assembleDebugAndroidTest :pos:assembleDebug :pos:assembleDebugAndroidTest
adb devices -l
```

Versi POS ini menggunakan `versionCode=9`. Untuk upgrade gunakan package ID dan signer yang sama, lalu instal in-place dengan `adb -d install --no-streaming -r <apk>` pada tablet uji. Migrasi Room 1 → 2 mempertahankan riwayat penjualan, baris historis, antrean cetak, dan outbox. Migrasi menghapus katalog pilot dan draft dari mode demo. Kasir masuk ulang untuk menyiapkan katalog resmi.

Build standar mengakses `https://hopenoodles.my.id`. Untuk uji staging, build **debug** menerima flag `-PhopePosStagingUrl=https://host-staging`. Distribusi operasional menggunakan build standar dengan signing release yang dikelola secara privat.

## Pengaturan Launcher

HOPe Launcher 1.1 memakai `versionCode=2`. Perbarui in-place dengan signer yang sama agar status Device Owner, shortcut, dan kredensial lama tetap tersedia. Launcher dapat diperbarui secara terpisah dari POS dan API website.

- **Daftar Aplikasi** menampilkan **Pengaturan Android** dan **Pengaturan Launcher**. Masukkan PIN admin untuk membuka pengaturan. Saat Kiosk Mode aktif, launcher memberi akses sementara ke aplikasi Pengaturan Android yang dipercaya sistem. Akses ditutup saat kembali ke launcher atau sesi dua menit berakhir.
- Saat pertama masuk admin setelah memperbarui launcher yang sudah punya password, masukkan password admin lama lalu buat dan konfirmasi PIN baru. Tablet baru meminta pembuatan PIN saat pertama dikonfigurasi. Untuk mengganti PIN berikutnya, gunakan **Pengaturan Launcher → Ubah PIN**.
- Pada tablet uji, verifikasi PIN lama dan baru, penolakan PIN salah, pembatasan percobaan setelah restart, akses Pengaturan dari daftar aplikasi saat kiosk aktif, dan pemulihan pembatasan ketika kembali ke launcher.

## Operasi

1. Ambil ID perangkat dari **Aktivasi Kasir** dan daftarkan perangkat, cabang dan pengguna pada konfigurasi privat website. Masuk dengan akun HOPe. Kasir dapat bertransaksi setelah sinkronisasi awal selesai. Waktu perangkat mengikuti waktu otomatis.
2. Katalog, kategori, estimasi stok, BOM, daftar pesanan, dan reward memakai data lokal hasil sync website. Gambar resmi tersimpan di direktori aplikasi berdasarkan versi gambar. Background sync berjalan sekitar setiap 15 menit sesuai penjadwalan Android dan dipicu lagi ketika jaringan kembali, POS dibuka, atau kasir meminta sinkronisasi.
3. Checkout tunai, QRIS, dan GoFood menyimpan transaksi, item, UUID, dan antrean cetak dalam transaksi Room. QRIS dan GoFood dapat disimpan tanpa bukti foto. Waktu serta nominal asli tetap tersedia pada struk dan riwayat meski pengiriman tertunda.
4. Pesanan online dapat dimuat dari snapshot pending. Produk mengikuti harga katalog POS yang dilihat sebelum bayar. Website memeriksa versi pesanan saat pengiriman. Pilih reward dari keranjang pesanan. Poin diperiksa kembali oleh website ketika transaksi diposting.
5. Periksa **Riwayat** untuk konflik dan status koreksi. Transaksi tersinkron yang dihapus atau diretur di website dibersihkan dari riwayat lokal saat sinkronisasi. Revisi jumlah dan retur hanya tersedia untuk transaksi tersinkron dan akun yang punya izin penjualan. Rekap per tanggal WIB menampilkan transaksi perangkat serta angka website yang terakhir diterima.
6. Untuk printer, pasangkan via pengaturan Android, beri izin Bluetooth, lalu pilih printer dan mode pemotong dari **Pengaturan** POS. Periksa struk fisik jika status pengiriman cetak tidak pasti.
7. **Stok Opname** dapat diisi sesuai kebutuhan. Laporan yang tersimpan di perangkat menunggu sinkronisasi bila jaringan putus. Web menampilkannya di **Stok → Stok Opname → Laporan Stok Opname POS** tanpa membukukan perubahan saldo.
8. **Tutup Kasir** mengirim antrean transaksi dan koreksi kasir, lalu menampilkan rekap cabang hari ini (WIB) dari website. Pilih **Cetak & Keluar** untuk mencetak dan mengakhiri sesi. Web menampilkan rekap per cabang dan tanggal di **Transaksi & Pembayaran → Rekap Harian POS**. Untuk mengakhiri sesi tanpa mencetak, pilih nama kasir lalu **Keluar**.

Terapkan `db/updates_pos_stock_opname_reports.sql` pada database website bersama pembaruan API sebelum mendistribusikan POS yang baru.

## Regression test

```powershell
node --test .\pos\tests\room_migration.test.cjs
.\gradlew.bat :launcher:connectedDebugAndroidTest :pos:connectedDebugAndroidTest
```

Tes Node memerlukan `node:sqlite`. Instrumentation menguji migrasi Room dan transaksi lokal setelah database dibuka ulang. Gunakan tablet staging untuk uji putus jaringan → transaksi → restart → reconnect dan bandingkan UUID serta rekap server. Prosedur backend, smoke test WebView, dan urutan deployment ada di `../../docs/pos-android-offline.md`.
