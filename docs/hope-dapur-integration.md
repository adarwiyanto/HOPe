# Integrasi Dapur dan HOPe

Kedua aplikasi membuat token acak yang sama secara otomatis pada folder privat
akun hosting /home/adey8293/private/hope-dapur-integration.key. Token dibuat
pada penggunaan pertama, disimpan dengan izin 0600 dan digunakan kembali.
Jangan menyalin token ke GitHub atau folder yang dapat diakses melalui web.

Kedua aplikasi harus berjalan pada akun cPanel yang sama dan PHP harus dapat
membaca serta menulis folder privat tersebut. Pastikan kedua PR telah di-deploy.
Buka pemeriksaan koneksi pada kedua aplikasi. Jika token belum tersedia, periksa
izin filesystem dan log PHP. Jika kedua website dipindah ke hosting yang
berbeda, mekanisme kunci bersama perlu dirancang kembali.

Jadwalkan php tools/hope_sync.php di server Dapur untuk sinkronisasi otomatis.
Uji penerimaan barang pada lingkungan uji sebelum transaksi operasional.
