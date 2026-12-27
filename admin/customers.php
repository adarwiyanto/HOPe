<?php
require_once __DIR__ . '/../core/db.php';
require_once __DIR__ . '/../core/functions.php';
require_once __DIR__ . '/../core/security.php';
require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/csrf.php';

require_once __DIR__ . '/../core/customer_profile.php';

start_secure_session();
if (!current_user_is_owner()) {
  http_response_code(403);
  exit('Akses khusus owner.');
}
require_admin();
ensure_landing_order_tables();
ensure_customer_username_schema();

$err = $_SESSION['customers_err'] ?? '';
unset($_SESSION['customers_err']);
$requestedPage = max(1, (int)($_GET['page'] ?? 1));

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
  csrf_check();
  $action = $_POST['action'] ?? '';
  if ($action === 'update_customer') {
    try {
      $id = (int)($_POST['customer_id'] ?? 0);
      $name = trim((string)($_POST['name'] ?? ''));
      $username = normalize_username((string)($_POST['username'] ?? ''));
      $points = filter_var($_POST['points'] ?? null, FILTER_VALIDATE_INT,
        ['options' => ['min_range' => -2147483648, 'max_range' => 2147483647]]);
      if ($id <= 0 || $points === false) throw new InvalidArgumentException('Data pelanggan atau saldo poin tidak valid.');
      with_customer_identity_lock(static function (PDO $db) use ($id, $name, $username, $points): void {
        validate_customer_identity($name, $username, $id);
        $db->prepare('UPDATE customers SET name=?, username=?, loyalty_points=? WHERE id=?')
          ->execute([$name, $username, $points, $id]);
      });
    } catch (Throwable $error) {
      $_SESSION['customers_err'] = $error->getMessage();
    }
  }
  if ($action === 'delete_customer') {
    $customerId = (int)($_POST['customer_id'] ?? 0);
    if ($customerId > 0) {
      $stmt = db()->prepare("DELETE FROM customers WHERE id = ?");
      $stmt->execute([$customerId]);
    }
  }
  redirect(base_url('admin/customers.php?page=' . $requestedPage));
}

$pageSize = 200;
$totalCustomers = (int)db()->query('SELECT COUNT(*) FROM customers')->fetchColumn();
$totalPages = max(1, (int)ceil($totalCustomers / $pageSize));
$page = min($totalPages, $requestedPage);
$offset = ($page - 1) * $pageSize;
$customers = db()->query("
  SELECT c.id, c.name, c.username, c.email, c.phone, c.loyalty_points, c.created_at,
         MAX(o.created_at) AS last_order_at,
         COUNT(o.id) AS order_count
  FROM customers c
  LEFT JOIN orders o ON o.customer_id = c.id
  GROUP BY c.id
  ORDER BY last_order_at DESC, c.created_at DESC, c.id DESC
  LIMIT $pageSize OFFSET $offset
")->fetchAll();

$customCss = setting('custom_css', '');
?>
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Data Pelanggan</title>
  <link rel="icon" href="<?php echo e(favicon_url()); ?>">
  <link rel="stylesheet" href="<?php echo e(asset_url('assets/app.css')); ?>">
  <style><?php echo $customCss; ?></style>
</head>
<body>
<div class="container">
  <?php include __DIR__ . '/partials_sidebar.php'; ?>
  <div class="main">
    <div class="topbar">
      <button class="btn" data-toggle-sidebar type="button">Menu</button>
      <div class="badge">Data Pelanggan</div>
    </div>

    <div class="content">
      <div class="card">
        <h3 style="margin-top:0">Pelanggan Landing Page</h3>
        <?php if ($err): ?>
          <div class="card" style="border-color:rgba(251,113,133,.35);background:rgba(251,113,133,.10)"><?php echo e($err); ?></div>
        <?php endif; ?>
        <table class="table">
          <thead>
            <tr>
              <th>Nama</th>
              <th>Telepon/WA</th>
              <th>Poin</th>
              <th>Order</th>
              <th>Order Terakhir</th>
              <th>Terdaftar</th>
              <th>Aksi</th>
            </tr>
          </thead>
          <tbody>
            <?php if (empty($customers)): ?>
              <tr><td colspan="7">Belum ada data pelanggan.</td></tr>
            <?php else: ?>
              <?php foreach ($customers as $c): ?>
                <?php $contact = $c['phone'] ?: ($c['email'] ?: '-'); ?>
                <tr>
                  <td><?php echo e($c['name']); ?></td>
                  <td><?php echo e($contact); ?></td>
                  <td><?php echo e((string)($c['loyalty_points'] ?? 0)); ?></td>
                  <td><?php echo e((string)$c['order_count']); ?></td>
                  <td><?php echo e($c['last_order_at'] ?? '-'); ?></td>
                  <td><?php echo e($c['created_at']); ?></td>
                  <td>
                    <form method="post">
                      <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
                      <input type="hidden" name="action" value="update_customer">
                      <input type="hidden" name="customer_id" value="<?php echo e((string)$c['id']); ?>">
                      <label>Nama <input name="name" maxlength="160" value="<?php echo e($c['name']); ?>" required></label>
                      <label>Username <input name="username" maxlength="50" value="<?php echo e((string)$c['username']); ?>" required></label>
                      <label>Saldo poin <input type="number" name="points" value="<?php echo e((string)$c['loyalty_points']); ?>" required></label>
                      <button class="btn" type="submit">Simpan</button>
                    </form>
                    <form method="post" data-confirm="Hapus pelanggan ini?">
                      <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
                      <input type="hidden" name="action" value="delete_customer">
                      <input type="hidden" name="customer_id" value="<?php echo e((string)$c['id']); ?>">
                      <button class="btn btn-ghost" type="submit">Hapus</button>
                    </form>
                  </td>
                </tr>
              <?php endforeach; ?>
            <?php endif; ?>
          </tbody>
        </table>
        <?php if ($totalPages > 1): ?>
          <nav aria-label="Halaman pelanggan">
            <?php if ($page > 1): ?><a class="btn" href="?page=<?php echo $page - 1; ?>">Sebelumnya</a><?php endif; ?>
            <span>Halaman <?php echo $page; ?> / <?php echo $totalPages; ?></span>
            <?php if ($page < $totalPages): ?><a class="btn" href="?page=<?php echo $page + 1; ?>">Berikutnya</a><?php endif; ?>
          </nav>
        <?php endif; ?>
      </div>
    </div>
  </div>
</div>
<script defer src="<?php echo e(asset_url('assets/app.js')); ?>"></script>
</body>
</html>
