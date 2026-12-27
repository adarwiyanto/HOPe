<?php
require_once __DIR__ . '/customer_auth.php';
require_once __DIR__ . '/email.php';

function validate_customer_identity(string $name, string $username, int $customerId = 0): void {
  if ($name === '' || mb_strlen($name) > 160) {
    throw new InvalidArgumentException('Nama wajib diisi, maksimal 160 karakter.');
  }
  if (!is_valid_username($username)) {
    throw new InvalidArgumentException('Username harus 3–50 karakter dan hanya boleh berisi huruf, angka, titik, garis bawah, atau strip.');
  }
  if (username_exists_anywhere($username, 'customer', $customerId)) {
    throw new InvalidArgumentException('Username sudah digunakan.');
  }
}

function customer_email_exists(string $email, int $customerId = 0): bool {
  $stmt = db()->prepare('SELECT 1 FROM customers WHERE LOWER(email)=? AND id<>? LIMIT 1');
  $stmt->execute([$email, $customerId]);
  return (bool)$stmt->fetchColumn();
}

function validate_customer_phone(string $phone, int $customerId = 0): void {
  if (!preg_match('/^\+?[0-9][0-9 -]{6,20}$/D', $phone)) {
    throw new InvalidArgumentException('Nomor telepon tidak valid.');
  }
  $digits = preg_replace('/\D/', '', $phone);
  if (strlen($digits) < 7) throw new InvalidArgumentException('Nomor telepon tidak valid.');
  $alternative = str_starts_with($digits, '0') ? '62' . substr($digits, 1) : $digits;
  if (str_starts_with($digits, '62')) $alternative = '0' . substr($digits, 2);
  $stmt = db()->prepare("SELECT 1 FROM customers WHERE REPLACE(REPLACE(REPLACE(phone,' ',''),'-',''),'+','') IN (?,?) AND id<>? LIMIT 1");
  $stmt->execute([$digits, $alternative, $customerId]);
  if ($stmt->fetchColumn()) {
    throw new InvalidArgumentException('Nomor telepon sudah terdaftar.');
  }
}

function send_customer_email_code(string $purpose, string $email, array $data): void {
  $rateId = $_SERVER['REMOTE_ADDR'] ?? 'unknown';
  $emailRateId = strtolower($email);
  if (!rate_limit_check('customer_email_ip', $rateId, 5) ||
      !rate_limit_check('customer_email_address', $emailRateId, 5)) {
    throw new InvalidArgumentException('Terlalu banyak permintaan kode. Coba lagi nanti.');
  }
  rate_limit_record('customer_email_ip', $rateId);
  rate_limit_record('customer_email_address', $emailRateId);
  $code = (string)random_int(100000, 999999);
  if (!send_email_smtp($email, 'Kode verifikasi akun pelanggan', "Kode verifikasi Anda: $code. Berlaku 10 menit.")) {
    throw new InvalidArgumentException('Kode verifikasi gagal dikirim. Coba lagi nanti.');
  }
  $_SESSION[$purpose] = [
    'hash' => password_hash($code, PASSWORD_DEFAULT),
    'expires' => time() + 600,
    'attempts' => 0,
    'data' => $data,
  ];
}

function confirm_customer_email_code(string $purpose, string $code): array {
  $pending = $_SESSION[$purpose] ?? [];
  if (!$pending || $pending['expires'] < time() || $pending['attempts'] >= 5) {
    unset($_SESSION[$purpose]);
    throw new InvalidArgumentException('Kode kedaluwarsa atau percobaan habis. Minta kode baru.');
  }
  $_SESSION[$purpose]['attempts']++;
  if (!password_verify(trim($code), $pending['hash'])) {
    throw new InvalidArgumentException('Kode verifikasi salah.');
  }
  unset($_SESSION[$purpose]);
  return $pending['data'];
}

function employee_email_exists(string $email): bool {
  ensure_user_profile_columns();
  $stmt = db()->prepare('SELECT 1 FROM users WHERE LOWER(email)=? LIMIT 1');
  $stmt->execute([$email]);
  return (bool)$stmt->fetchColumn();
}

function validate_customer_email(string $email): void {
  if (strlen($email) > 190 || !filter_var($email, FILTER_VALIDATE_EMAIL)) {
    throw new InvalidArgumentException('Email tidak valid.');
  }
}

function validate_customer_demographics(string $gender, string $birthDate): void {
  if (!in_array($gender, ['male', 'female', 'other'], true)) {
    throw new InvalidArgumentException('Jenis kelamin tidak valid.');
  }
  $birth = DateTimeImmutable::createFromFormat('!Y-m-d', $birthDate);
  if (!$birth || $birth->format('Y-m-d') !== $birthDate || $birth > new DateTimeImmutable('today')) {
    throw new InvalidArgumentException('Tanggal lahir tidak valid.');
  }
}

/** Serialize identity checks and writes, including equivalent legacy phone numbers. */
function with_customer_identity_lock(callable $write): mixed {
  $db = db();
  $name = 'hope_identity_' . sha1((string)$db->query('SELECT DATABASE()')->fetchColumn());
  $lock = $db->prepare('SELECT GET_LOCK(?, 5)');
  $lock->execute([$name]);
  if ((int)$lock->fetchColumn() !== 1) throw new RuntimeException('Coba simpan kembali.');
  try {
    return $write($db);
  } finally {
    $db->prepare('DO RELEASE_LOCK(?)')->execute([$name]);
  }
}

function register_customer_profile(array $data, bool $verified = false): ?array {
  return with_customer_identity_lock(static function (PDO $db) use ($data, $verified): ?array {
    $email = $data['email'];
    $customerExists = customer_email_exists($email);
    if (!$verified && ($customerExists || employee_email_exists($email))) return null;
    if ($customerExists) {
      throw new InvalidArgumentException('Email telah terdaftar sebagai pelanggan. Silakan masuk dengan akun tersebut.');
    }
    validate_customer_identity($data['name'], $data['username']);
    validate_customer_phone($data['phone']);
    $db->prepare('INSERT INTO customers (name, username, email, phone, password_hash, gender, birth_date)
      VALUES (?,?,?,?,?,?,?)')->execute([$data['name'], $data['username'], $email, $data['phone'],
        $data['hash'], $data['gender'], $data['birthDate']]);
    $stmt = $db->prepare('SELECT * FROM customers WHERE id=?');
    $stmt->execute([(int)$db->lastInsertId()]);
    return $stmt->fetch();
  });
}

function save_customer_profile(int $id, array $data, bool $verified = false): bool {
  return with_customer_identity_lock(static function (PDO $db) use ($id, $data, $verified): bool {
    $stmt = $db->prepare('SELECT email FROM customers WHERE id=?');
    $stmt->execute([$id]);
    $row = $stmt->fetch();
    if (!$row || (string)$row['email'] !== $data['previousEmail']) {
      throw new RuntimeException('Profil telah berubah. Muat ulang halaman dan coba lagi.');
    }

    validate_customer_identity($data['name'], $data['username'], $id);
    validate_customer_phone($data['phone'], $id);
    validate_customer_email($data['email']);
    validate_customer_demographics($data['gender'], $data['birthDate']);
    $changed = $data['email'] !== strtolower((string)$row['email']);
    if ($changed && customer_email_exists($data['email'], $id)) {
      throw new InvalidArgumentException('Email sudah digunakan pelanggan lain.');
    }
    if ($changed && !$verified) return false;

    $db->prepare('UPDATE customers SET name=?, username=?, phone=?, email=?, gender=?, birth_date=? WHERE id=?')
      ->execute([$data['name'], $data['username'], $data['phone'], $changed ? $data['email'] : $row['email'],
        $data['gender'], $data['birthDate'], $id]);
    return true;
  });
}
