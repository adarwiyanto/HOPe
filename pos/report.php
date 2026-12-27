<?php
require_once __DIR__ . '/../core/db.php';
require_once __DIR__ . '/../core/functions.php';
require_once __DIR__ . '/../core/security.php';
require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/permissions.php';
require_once __DIR__ . '/../core/csrf.php';
require_once __DIR__ . '/../core/inventory.php';
require_once __DIR__ . '/../core/pos_daily_report.php';

start_secure_session();
require_login();
require_menu_access('pos');
header('Cache-Control: no-store');
$tz = new DateTimeZone('Asia/Jakarta');
$now = new DateTimeImmutable('now', $tz);
$today = $now->setTime(0, 0);
$closing = ($_GET['close'] ?? '') === '1';
$selected = $closing ? $today->format('Y-m-d') : (string)($_GET['date'] ?? $today->format('Y-m-d'));
$day = DateTimeImmutable::createFromFormat('!Y-m-d', $selected, $tz);
if (!$day || $day->format('Y-m-d') !== $selected || $day > $today) {
  $day = $today;
  $selected = $today->format('Y-m-d');
}
$me = current_user();
$cashier = (string)($me['name'] ?? 'Kasir');
$branchId = active_branch_id();
$storeName = setting('store_name', app_config()['app']['name']);
$storeLogo = (string)setting('store_logo', '');
$logoSrc = $storeLogo === '' ? '' : (preg_match('/^https?:\/\//i', $storeLogo) ? $storeLogo : upload_url($storeLogo, 'image'));
$pending = !empty($_SESSION['pos_cart']) || !empty($_SESSION['pos_reward_cart']) || !empty($_SESSION['pos_order_id']);
$summary = null;
$error = '';
$branchName = 'Cabang #' . $branchId;
try {
  $stmt = db()->prepare('SELECT branch_name FROM branches WHERE id=?');
  $stmt->execute([$branchId]);
  $branchName = (string)($stmt->fetchColumn() ?: $branchName);
  $summary = pos_daily_report_fetch(db(), $branchId, $day);
} catch (Throwable $e) {
  error_log('POS daily report: ' . $e->getMessage());
  $error = 'Rekap tidak dapat dimuat. Coba lagi sebelum tutup kasir.';
}
$lines = [];
$payload = null;
if ($summary !== null) {
  $money = fn($value) => 'Rp ' . format_number_id($value, 0);
  $lines = [
    ['label' => 'Jumlah transaksi', 'value' => (string)$summary['transactions']],
    ['label' => 'Transaksi aktif', 'value' => (string)$summary['active']],
    ['label' => 'Jumlah item', 'value' => format_number_id($summary['qty'], 0)],
    ['label' => 'Tunai', 'value' => $money($summary['payments']['cash'])],
    ['label' => 'QRIS', 'value' => $money($summary['payments']['qris'])],
    ['label' => 'GoFood', 'value' => $money($summary['payments']['gofood'])],
    ['label' => 'Pembayaran lain', 'value' => $money($summary['payments']['other'])],
    ['label' => 'Penjualan kotor', 'value' => $money($summary['gross'])],
    ['label' => 'Retur (' . $summary['returns'] . ')', 'value' => $money($summary['refunds'])],
    ['label' => 'PENJUALAN BERSIH', 'value' => $money($summary['net']), 'emphasis' => true],
  ];
  $payload = [
    'document_type' => 'sales_report',
    'receipt_id' => 'RPT-' . $branchId . '-' . $day->format('Ymd'),
    'tanggal_jam' => $now->format('d/m/Y H:i'),
    'cashier' => $cashier,
    'store_name' => $storeName,
    'store_subtitle' => $branchName,
    'store_address' => setting('store_address', ''),
    'store_phone' => setting('store_phone', ''),
    'logo_url' => $logoSrc,
    'footer' => setting('receipt_footer', ''),
    'report_title' => 'REKAP PENJUALAN HARIAN',
    'period_label' => $day->format('d/m/Y') . ' (WIB)',
    'summary_lines' => $lines,
    'items' => array_map(fn($p) => $p + ['price' => 0], $summary['products']),
    'total' => (int)round($summary['net']),
    'paper_width' => 58,
  ];
}
?>
<!doctype html>
<html lang="id">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title><?php echo $closing ? 'Tutup Kasir' : 'Rekap Penjualan Harian'; ?></title>
  <link rel="stylesheet" href="<?php echo e(asset_url('pos/receipt-print.css')); ?>">
  <link rel="stylesheet" href="<?php echo e(asset_url('pos/report-print.css')); ?>">
</head>
<body>
<main class="receipt-page report-page" data-receipt-bridge="1" data-document-type="sales_report"
  data-is-android-app="<?php echo is_android_app_request() ? '1' : '0'; ?>" data-android-bridge-name="AndroidBridge">
  <div class="receipt-toolbar no-print">
    <div>
      <h1><?php echo $closing ? 'Tutup Kasir' : 'Rekap Penjualan Harian'; ?></h1>
      <p><?php echo e($branchName); ?> � <?php echo e($day->format('d/m/Y')); ?></p>
      <?php if (!$closing): ?>
        <form method="get" class="report-date">
          <label for="report-date">Tanggal</label>
          <input id="report-date" type="date" name="date" value="<?php echo e($selected); ?>" max="<?php echo e($today->format('Y-m-d')); ?>" required>
          <button class="btn btn-secondary" type="submit">Tampilkan</button>
        </form>
      <?php endif; ?>
    </div>
    <div class="receipt-toolbar-actions">
      <?php if ($summary !== null): ?>
        <button class="btn" type="button" data-print-via-app>Cetak Rekap 58 mm</button>
        <button class="btn btn-secondary" type="button" data-print-window>Print Browser</button>
        <button class="btn btn-muted" type="button" data-open-printer-settings hidden>Pengaturan Printer</button>
      <?php endif; ?>
      <a class="btn btn-secondary" href="<?php echo e(base_url('pos/index.php')); ?>">Kembali ke POS</a>
      <?php if ($closing && $summary !== null && !$pending): ?>
        <form method="post" action="<?php echo e(base_url('pos/logout.php')); ?>">
          <input type="hidden" name="_csrf" value="<?php echo e(csrf_token()); ?>">
          <button class="btn report-close" type="submit">Selesaikan &amp; Logout</button>
        </form>
      <?php endif; ?>
    </div>
  </div>
  <?php if ($closing && $pending): ?>
    <div class="receipt-notice is-warn no-print">Selesaikan atau batalkan transaksi aktif sebelum logout.</div>
  <?php endif; ?>
  <div class="receipt-notice no-print" data-receipt-bridge-notice hidden></div>
  <?php if ($error): ?>
    <div class="receipt-error"><?php echo e($error); ?></div>
  <?php else: ?>
    <article class="receipt report-receipt" aria-label="Rekap penjualan">
      <header class="receipt-header">
        <?php if ($logoSrc): ?><div class="receipt-logo"><img src="<?php echo e($logoSrc); ?>" alt=""></div><?php endif; ?>
        <div class="receipt-store">
          <div class="receipt-store-name"><?php echo e($storeName); ?></div>
          <div class="receipt-store-line"><?php echo e($branchName); ?></div>
        </div>
      </header>
      <h2>REKAP PENJUALAN HARIAN</h2>
      <div class="receipt-meta">
        <div>Tanggal: <?php echo e($day->format('d/m/Y')); ?> (WIB)</div>
        <div>Dicetak: <?php echo e($now->format('d/m/Y H:i')); ?></div>
        <div>Oleh: <?php echo e($cashier); ?></div>
      </div>
      <h3>RINCIAN PRODUK TERJUAL</h3>
      <div class="receipt-items">
        <?php foreach ($summary['products'] as $item): ?>
          <div class="receipt-item">
            <div class="receipt-item-name"><?php echo e($item['name']); ?></div>
            <div class="receipt-item-row">
              <span><?php echo e(format_number_id($item['qty'], 0)); ?> item</span>
              <span>Rp <?php echo e(format_number_id($item['subtotal'], 0)); ?></span>
            </div>
          </div>
        <?php endforeach; ?>
        <?php if (!$summary['products']): ?><div>Belum ada produk terjual.</div><?php endif; ?>
      </div>
      <div class="receipt-summary">
        <?php foreach ($lines as $line): ?>
          <div class="receipt-line<?php echo !empty($line['emphasis']) ? ' report-emphasis' : ''; ?>">
            <span><?php echo e($line['label']); ?></span><span><?php echo e($line['value']); ?></span>
          </div>
        <?php endforeach; ?>
      </div>
    </article>
  <?php endif; ?>
</main>
<?php if ($payload !== null): ?>
  <script id="receipt-bridge-payload" type="application/json"><?php echo json_encode($payload, JSON_UNESCAPED_UNICODE | JSON_HEX_TAG | JSON_HEX_AMP | JSON_HEX_APOS | JSON_HEX_QUOT); ?></script>
  <script src="<?php echo e(asset_url('pos/receipt-bridge.js')); ?>"></script>
<?php endif; ?>
</body>
</html>
