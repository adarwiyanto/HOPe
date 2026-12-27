<?php
function app_config_path(): string {
  $configured = getenv('HOPE_CONFIG_FILE');
  return $configured !== false && $configured !== '' ? $configured : __DIR__ . '/../config.php';
}

function app_config(): array {
  static $cfg = null;
  if ($cfg !== null) return $cfg;

  $path = app_config_path();
  if (!is_file($path)) {
    if (getenv('HOPE_CONFIG_FILE')) {
      http_response_code(503);
      exit('Konfigurasi HOPE belum tersedia.');
    }
    // Jika belum diinstal, arahkan ke installer.
    header('Location: install/index.php');
    exit;
  }
  $cfg = require $path;
  return $cfg;
}

function db(): PDO {
  static $pdo = null;
  if ($pdo !== null) return $pdo;

  $cfg = app_config()['db'];
  $dsn = "mysql:host={$cfg['host']};port={$cfg['port']};dbname={$cfg['name']};charset={$cfg['charset']}";
  $pdo = new PDO($dsn, $cfg['user'], $cfg['pass'], [
    PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
    PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
  ]);
  return $pdo;
}
