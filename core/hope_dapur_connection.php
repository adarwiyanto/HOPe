<?php
declare(strict_types=1);

// Keep the shared token in the server environment or the private config.php.
function hope_dapur_token(): string {
    $token = getenv('HOPE_DAPUR_API_TOKEN');
    if (is_string($token) && trim($token) !== '') return trim($token);
    $cfg = app_config();
    return trim((string)($cfg['integrations']['hope_dapur_token'] ?? ''));
}
function hope_dapur_token_ready(): bool {
    return strlen(hope_dapur_token()) >= 32;
}
function hope_dapur_request(string $url, ?array $body=null): array {
    $token = hope_dapur_token();
    if (strlen($token) < 32) throw new RuntimeException('Token integrasi belum tersedia atau kurang dari 32 karakter pada server ini.');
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
