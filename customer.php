<?php
require_once __DIR__ . '/core/db.php';
require_once __DIR__ . '/core/functions.php';
require_once __DIR__ . '/core/security.php';
require_once __DIR__ . '/core/auth.php';
require_once __DIR__ . '/core/customer_profile.php';
require_once __DIR__ . '/core/csrf.php';

start_secure_session();
ensure_landing_order_tables();
ensure_loyalty_rewards_table();
ensure_customer_username_schema();
customer_bootstrap_from_cookie();

$err = '';
$notice = '';
if (!empty($_SESSION['customer_notice'])) {
  $notice = (string)$_SESSION['customer_notice'];
  unset($_SESSION['customer_notice']);
}
if (!empty($_SESSION['customer_err'])) {
  $err = (string)$_SESSION['customer_err'];
  unset($_SESSION['customer_err']);
}

$customer = customer_current();
if ($customer) {
  $stmt = db()->prepare("SELECT * FROM customers WHERE id = ? LIMIT 1");
  $stmt->execute([(int)$customer['id']]);
  $customer = $stmt->fetch() ?: null;
}

if ($customer && ($_SERVER['REQUEST_METHOD'] ?? '') === 'POST') {
  try {
    csrf_check();
    $action = $_POST['action'] ?? '';
    $id = (int)$customer['id'];
    if ($action === 'confirm_email') {
      $data = confirm_customer_email_code('customer_profile_email', (string)($_POST['code'] ?? ''));
      if ($data['id'] !== $id) throw new RuntimeException('Minta kode verifikasi baru.');
      save_customer_profile($id, $data, true);
    } elseif ($action === 'save_profile') {
      unset($_SESSION['customer_profile_email']);
      $data = [
        'id' => $id,
        'name' => trim((string)($_POST['name'] ?? '')),
        'username' => normalize_username((string)($_POST['username'] ?? '')),
        'phone' => trim((string)($_POST['phone'] ?? '')),
        'email' => strtolower(trim((string)($_POST['email'] ?? ''))),
        'gender' => (string)($_POST['gender'] ?? ''),
        'birthDate' => (string)($_POST['birth_date'] ?? ''),
        'previousEmail' => (string)($customer['email'] ?? ''),
      ];
      if (!save_customer_profile($id, $data)) {
        send_customer_email_code('customer_profile_email', $data['email'], $data);
        $_SESSION['customer_notice'] = 'Masukkan kode dari email baru untuk menyimpan perubahan profil.';
        redirect(base_url('customer.php'));
      }
    } else {
      throw new RuntimeException('Aksi profil tidak valid.');
    }
    $_SESSION['customer_notice'] = 'Profil berhasil disimpan.';
    header('Location: ' . base_url('customer.php'));
    exit;
  } catch (Throwable $ex) {
    $err = $ex->getMessage();
  }
}

$rewards = db()->query("
  SELECT lr.id, lr.points_required, p.name
  FROM loyalty_rewards lr
  JOIN products p ON p.id = lr.product_id
  ORDER BY lr.points_required ASC
")->fetchAll();

$orders = [];
$orderItemsByOrder = [];
if ($customer) {
  $stmt = db()->prepare("SELECT id, order_code, status, created_at, completed_at FROM orders WHERE customer_id = ? ORDER BY id DESC LIMIT 50");
  $stmt->execute([(int)$customer['id']]);
  $orders = $stmt->fetchAll();

  if (!empty($orders)) {
    $orderIds = array_map(static fn(array $o): int => (int)$o['id'], $orders);
    $placeholders = implode(',', array_fill(0, count($orderIds), '?'));
    $stmt = db()->prepare("SELECT oi.order_id, oi.qty, oi.price_each, oi.subtotal, p.name AS product_name
      FROM order_items oi
      JOIN products p ON p.id = oi.product_id
      WHERE oi.order_id IN ($placeholders)
      ORDER BY oi.id ASC");
    $stmt->execute($orderIds);
    foreach ($stmt->fetchAll() as $item) {
      $orderId = (int)$item['order_id'];
      if (!isset($orderItemsByOrder[$orderId])) {
        $orderItemsByOrder[$orderId] = [];
      }
      $orderItemsByOrder[$orderId][] = $item;
    }
  }
}

$genderLabels = [
  'male' => 'Laki-laki',
  'female' => 'Perempuan',
  'other' => 'Lainnya',
];
$statusLabels = [
  'pending' => 'Pending',
  'processing' => 'Diproses',
  'completed' => 'Selesai',
  'cancelled' => 'Dibatalkan',
];
$customCss = setting('custom_css', '');
?>
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Akun Pelanggan</title>
  <link rel="icon" href="<?php echo e(favicon_url()); ?>">
  <link rel="stylesheet" href="<?php echo e(asset_url('assets/app.css')); ?>">
  <style><?php echo $customCss; ?></style>
  <style>
    .customer-hero{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
    .customer-grid{display:grid;gap:16px;grid-template-columns:repeat(auto-fit,minmax(260px,1fr))}
    .customer-meta{display:grid;gap:8px}
    .customer-badge{display:inline-flex;align-items:center;gap:6px;padding:6px 10px;border-radius:999px;background:rgba(59,130,246,.12);color:#1d4ed8;font-weight:600}
    .order-card{margin-top:12px}
    .order-items{margin-top:8px}
    .complete-profile-card{border-color:rgba(245,158,11,.35);background:rgba(245,158,11,.08)}
    .inline-profile-form{display:grid;gap:10px;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));align-items:end;margin-top:12px}
  </style>
</head>
<body>
  <div class="container">
    <div class="main">
      <div class="topbar"><a class="btn" href="<?php echo e(base_url('index.php')); ?>">← Kembali</a></div>
      <div class="content">
        <div class="card customer-hero">
          <div>
            <h2 style="margin:0">Akun Pelanggan</h2>
            <p style="margin:6px 0 0;color:var(--muted)">Kelola akun, cek poin loyalti, dan lihat riwayat belanja.</p>
          </div>
          <?php if ($customer): ?><a class="btn" href="<?php echo e(base_url('customer_logout.php')); ?>">Logout</a><?php endif; ?>
        </div>

        <?php if ($notice): ?><div class="card" style="margin-top:12px;border-color:rgba(16,185,129,.3);background:rgba(16,185,129,.08)"><?php echo e($notice); ?></div><?php endif; ?>
        <?php if ($err): ?><div class="card" style="margin-top:12px;border-color:rgba(251,113,133,.35);background:rgba(251,113,133,.10)"><?php echo e($err); ?></div><?php endif; ?>

        <?php if (!$customer): ?>
          <div class="card" style="margin-top:16px">
            Silakan login dari halaman autentikasi umum.
            <div style="margin-top:10px"><a class="btn" href="<?php echo e(base_url('auth.php')); ?>">Masuk / Daftar</a></div>
          </div>
        <?php else: ?>
            <div class="card complete-profile-card" style="margin-top:16px">
              <h3 style="margin-top:0">Edit Profil</h3>
              <form method="post" class="inline-profile-form">
                <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
                <input type="hidden" name="action" value="save_profile">
                <?php foreach (['name' => ['Nama', 'text', 160], 'username' => ['Username', 'text', 50], 'phone' => ['Nomor Telepon', 'tel', 30], 'email' => ['Email', 'email', 190]] as $field => [$label, $type, $length]): ?>
                  <div class="row"><label><?php echo e($label); ?>
                    <input name="<?php echo e($field); ?>" type="<?php echo e($type); ?>" maxlength="<?php echo $length; ?>"
                      value="<?php echo e((string)($customer[$field] ?? '')); ?>" required>
                  </label></div>
                <?php endforeach; ?>
                <div class="row">
                  <label>Jenis Kelamin</label>
                  <select name="gender" required>
                    <option value="">Pilih</option>
                    <option value="male" <?php echo ($customer['gender'] ?? '') === 'male' ? 'selected' : ''; ?>>Laki-laki</option>
                    <option value="female" <?php echo ($customer['gender'] ?? '') === 'female' ? 'selected' : ''; ?>>Perempuan</option>
                    <option value="other" <?php echo ($customer['gender'] ?? '') === 'other' ? 'selected' : ''; ?>>Lainnya</option>
                  </select>
                </div>
                <div class="row">
                  <label>Tanggal Lahir</label>
                  <input name="birth_date" type="date" max="<?php echo e((new DateTimeImmutable('today'))->format('Y-m-d')); ?>" value="<?php echo e((string)($customer['birth_date'] ?? '')); ?>" required>
                </div>
                <button class="btn" type="submit">Simpan Profil</button>
              </form>
              <?php if (($_SESSION['customer_profile_email']['data']['id'] ?? null) === (int)$customer['id']): ?>
                <form method="post" class="inline-profile-form">
                  <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
                  <input type="hidden" name="action" value="confirm_email">
                  <div class="row"><label>Kode verifikasi email baru <input name="code" inputmode="numeric" autocomplete="one-time-code" required></label></div>
                  <button class="btn" type="submit">Verifikasi dan Simpan</button>
                </form>
              <?php endif; ?>
            </div>

          <div class="customer-grid" style="margin-top:16px">
            <div class="card">
              <h3 style="margin-top:0">Profil</h3>
              <div class="customer-meta">
                <div><strong>Nama:</strong> <?php echo e($customer['name'] ?? '-'); ?></div>
                <div><strong>Username:</strong> <?php echo e($customer['username'] ?? '-'); ?></div>
                <div><strong>Email:</strong> <?php echo e($customer['email'] ?? '-'); ?></div>
                <div><strong>Nomor Telepon:</strong> <?php echo e($customer['phone'] ?? '-'); ?></div>
                <div><strong>Jenis Kelamin:</strong> <?php echo e($genderLabels[$customer['gender'] ?? ''] ?? '-'); ?></div>
                <div><strong>Tanggal Lahir:</strong> <?php echo e($customer['birth_date'] ?? '-'); ?></div>
              </div>
            </div>
            <div class="card">
              <h3 style="margin-top:0">Poin Loyalti</h3>
              <div style="font-size:28px;font-weight:700;margin-bottom:8px"><?php echo e((string)($customer['loyalty_points'] ?? 0)); ?> poin</div>
              <div class="customer-badge">Gunakan poin untuk klaim reward di POS.</div>
            </div>
          </div>

          <div class="card" style="margin-top:16px">
            <h3 style="margin-top:0">Reward yang Tersedia</h3>
            <?php if (empty($rewards)): ?>
              <p style="margin:0;color:var(--muted)">Belum ada reward yang tersedia.</p>
            <?php else: ?>
              <table>
                <thead><tr><th>Reward</th><th>Poin Dibutuhkan</th></tr></thead>
                <tbody>
                <?php foreach ($rewards as $reward): ?>
                  <tr><td><?php echo e($reward['name']); ?></td><td><?php echo e((string)$reward['points_required']); ?> poin</td></tr>
                <?php endforeach; ?>
                </tbody>
              </table>
            <?php endif; ?>
          </div>

          <div class="card" style="margin-top:16px">
            <h3 style="margin-top:0">Riwayat Belanja</h3>
            <?php if (empty($orders)): ?>
              <p style="margin:0;color:var(--muted)">Belum ada riwayat pesanan.</p>
            <?php else: ?>
              <?php foreach ($orders as $order): ?>
                <?php
                  $orderId = (int)$order['id'];
                  $items = $orderItemsByOrder[$orderId] ?? [];
                  $orderTotal = 0.0;
                  foreach ($items as $it) {
                    $orderTotal += (float)$it['subtotal'];
                  }
                ?>
                <div class="card order-card">
                  <div style="display:flex;justify-content:space-between;gap:8px;flex-wrap:wrap">
                    <div>
                      <strong><?php echo e($order['order_code']); ?></strong>
                      <div style="color:var(--muted)"><?php echo e($order['created_at']); ?></div>
                    </div>
                    <div>
                      <span class="badge"><?php echo e($statusLabels[$order['status'] ?? ''] ?? (string)$order['status']); ?></span>
                      <div style="text-align:right;font-weight:700">Rp <?php echo e(format_number_id($orderTotal, 0)); ?></div>
                    </div>
                  </div>
                  <div class="order-items">
                    <table>
                      <thead><tr><th>Item</th><th>Qty</th><th>Harga</th><th>Subtotal</th></tr></thead>
                      <tbody>
                      <?php foreach ($items as $item): ?>
                        <tr>
                          <td><?php echo e($item['product_name']); ?></td>
                          <td><?php echo e((string)$item['qty']); ?></td>
                          <td>Rp <?php echo e(format_number_id((float)$item['price_each'], 0)); ?></td>
                          <td>Rp <?php echo e(format_number_id((float)$item['subtotal'], 0)); ?></td>
                        </tr>
                      <?php endforeach; ?>
                      </tbody>
                    </table>
                  </div>
                </div>
              <?php endforeach; ?>
            <?php endif; ?>
          </div>
        <?php endif; ?>
      </div>
    </div>
  </div>
  <script defer src="<?php echo e(asset_url('assets/app.js')); ?>"></script>
</body>
</html>
