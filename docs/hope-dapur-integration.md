# Integrasi Dapur dan HOPe

## Konfigurasi server

Pada kedua aplikasi, gunakan token acak yang sama, minimal 32 karakter.
Token dibaca dari environment `HOPE_DAPUR_API_TOKEN`. Jika variabel tidak tersedia,
aplikasi membaca `integrations.hope_dapur_token` dari array yang dikembalikan
oleh `config.php` privat. Environment memiliki prioritas.

Tambahkan bagian berikut ke array konfigurasi yang sudah ada di masing-masing
server. Pertahankan semua pengaturan database dan aplikasi yang ada.

```php
'integrations' => [
    'hope_dapur_token' => '', // isi token acak yang sama jika tidak memakai environment
],
```

Buat token dengan `bin2hex(random_bytes(32))` melalui PHP di lingkungan aman.
Simpan token hanya pada server. Jangan commit config.php atau membagikan token
melalui chat. Bila memakai environment, pastikan PHP web dan cron membacanya.

## Aktivasi dan pemeriksaan

1. Deploy kedua aplikasi beserta file konfigurasi privat.
2. Backup kedua database. Di Dapur, Owner membuka Produksi HOPE dan mengaktifkan
   migrasi tabel baru jika diminta. Di HOPe, gunakan Stok → Penerimaan Dapur Adena
   untuk mengaktifkan tabel penerimaan jika belum tersedia.
3. Di Dapur, buka Produksi HOPE → Sinkronisasi Produk dan tekan Periksa koneksi.
   Di HOPe, buka Penerimaan Dapur Adena dan gunakan Periksa koneksi.
4. Jalankan Sinkronisasi sekarang. Periksa waktu, jumlah, dan peringatan pada
   status terakhir. Produk yang satuannya berubah dinonaktifkan sampai
   rekonsiliasi. Stok historis tidak dipindahkan.
5. Jadwalkan `php tools/hope_sync.php` di direktori Dapur setiap lima menit
   menggunakan PHP CLI yang memiliki cURL dan akses konfigurasi yang sama.
   Kode keluar 1 menandakan kegagalan koneksi atau pengiriman.

Endpoint tetap memakai HTTPS. Untuk HTTP 401, periksa kesamaan token dan
penerusan header Authorization oleh Apache/PHP-FPM. Untuk HTTP 404, periksa
deployment kedua endpoint. Pemeriksaan status hanya membaca kesiapan schema
dan koneksi. Transaksi produksi serta penerimaan perlu diuji di staging dengan
stok uji sebelum digunakan dalam operasional.

Engine produksi HOPe memakai stok bahan baku bersama dan ledger barang jadi
tersendiri. Pengiriman baru menambah stok dan omset di HOPe setelah penerimaan
dikonfirmasi. Produk historis berawalan HOPE: tetap tersimpan untuk audit dan
perlu rekonsiliasi terpisah bila masih memiliki saldo.
