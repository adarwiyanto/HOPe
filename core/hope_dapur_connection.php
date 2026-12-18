<?php
declare(strict_types=1);

// Both production sites run under the same cPanel account. The private key is
// outside every document root and is never committed or exposed to a browser.
function hope_dapur_token(): string {
    static $cached = null;
    if ($cached !== null) return $cached;
    $dir = getenv('HOPE_DAPUR_PRIVATE_DIR') ?: '/home/adey8293/private';
    $path = $dir.'/hope-dapur-integration.key';
    if (!is_dir($dir) || !is_writable($dir)) return '';
    if (is_link($path)) return '';
    $oldMask = umask(0077);
    try { $handle = @fopen($path, 'c+'); }
    finally { umask($oldMask); }
    if (!$handle) return '';
    try {
        if (!flock($handle, LOCK_EX)) return '';
        $stat = fstat($handle);
        if (!$stat || ($stat['mode'] & 0170000) !== 0100000 || !@chmod($path, 0600)) return '';
        rewind($handle);
        $token = trim((string)stream_get_contents($handle));
        if ($token === '') {
            $token = bin2hex(random_bytes(32));
            rewind($handle);
            if (!ftruncate($handle, 0) || fwrite($handle, $token) !== strlen($token) || !fflush($handle)) return '';
        }
        if (!preg_match('/^[a-f0-9]{64}$/D', $token)) return '';
        $cached = $token;
        return $cached;
    } finally {
        flock($handle, LOCK_UN);
        fclose($handle);
    }
}
function hope_dapur_token_ready(): bool {
    return strlen(hope_dapur_token()) >= 32;
}
function hope_dapur_request(string $url, ?array $body=null): array {
    $token = hope_dapur_token();
    if (strlen($token) < 32) throw new RuntimeException('Token otomatis belum tersedia. Periksa izin folder privat integrasi pada server.');
    if (!function_exists('curl_init')) throw new RuntimeException('Ekstensi PHP cURL belum aktif.');
    $ch = curl_init($url);
    $options = [
        CURLOPT_RETURNTRANSFER => true, CURLOPT_CONNECTTIMEOUT => 5, CURLOPT_TIMEOUT => 20,
        CURLOPT_FOLLOWLOCATION => false,
        CURLOPT_HTTPHEADER => ['Authorization: Bearer '.$token, 'Accept: application/json', 'Content-Type: application/json']
    ];
    if ($body !== null) {
        $options[CURLOPT_POST] = true;
        $options[CURLOPT_POSTFIELDS] = json_encode($body, JSON_THROW_ON_ERROR);
    }
    curl_setopt_array($ch, $options);
    $response = curl_exec($ch);
    $status = (int)curl_getinfo($ch, CURLINFO_HTTP_CODE);
    $errno = curl_errno($ch);
    curl_close($ch);
    if ($errno !== 0) throw new RuntimeException('Koneksi API gagal (cURL '.$errno.'). Periksa DNS, TLS, dan akses keluar server.');
    if ($status === 401 || $status === 403) throw new RuntimeException('Autentikasi API ditolak (HTTP '.$status.'). Periksa token pada kedua server dan header Authorization.');
    if ($status === 404) throw new RuntimeException('Endpoint API belum tersedia (HTTP 404). Periksa deployment kedua aplikasi.');
    if ($status >= 300 && $status < 400) throw new RuntimeException('Endpoint API mengalihkan permintaan. Periksa alamat dan konfigurasi HTTPS.');
    if ($status < 200 || $status >= 300) throw new RuntimeException('API mengembalikan HTTP '.$status.'. Periksa log server tujuan.');
    $data = is_string($response) ? json_decode($response, true) : null;
    if (!is_array($data) || empty($data['ok'])) throw new RuntimeException('Respons API tidak sesuai format JSON integrasi.');
    return $data;
}
