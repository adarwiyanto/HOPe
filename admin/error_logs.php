<?php
require_once __DIR__ . '/../core/db.php';
require_once __DIR__ . '/../core/functions.php';
require_once __DIR__ . '/../core/security.php';
require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/permissions.php';
require_once __DIR__ . '/../core/registration_recaptcha_log.php';

start_secure_session();
require_admin();
if (!current_user_is_owner()) {
  http_response_code(403);
  exit('Forbidden');
}
header('Cache-Control: no-store');

$reasons = [
  'browser_script_load_failed' => 'Skrip Google gagal dimuat',
  'browser_script_not_ready' => 'Skrip Google belum siap',
  'browser_execute_failed' => 'Browser gagal meminta token dari Google',
  'browser_empty_token' => 'Google tidak mengembalikan token ke browser',
  'browser_widget_render_failed' => 'Checkbox reCAPTCHA gagal ditampilkan',
  'browser_widget_error' => 'Widget reCAPTCHA gagal menyelesaikan verifikasi',
  'browser_token_expired' => 'Verifikasi di browser kedaluwarsa',
  'missing_site_key' => 'Site key belum dikonfigurasi',
  'missing_secret_key' => 'Secret key belum dikonfigurasi',
  'missing_token' => 'Token tidak diterima server',
  'siteverify_request_failed' => 'Server gagal menghubungi Google Site Verify',
  'invalid_siteverify_response' => 'Respons Google Site Verify tidak valid',
  'google_rejected' => 'Google menolak verifikasi',
  'action_mismatch' => 'Action dari Google berbeda dari customer_register',
  'score_below_minimum' => 'Skor reCAPTCHA di bawah ambang minimum',
];
$logs = [];
$readFailed = false;
try {
  ensure_registration_recaptcha_log_table();
  $logs = db()->query(
    'SELECT created_at, source, reason, details FROM registration_recaptcha_errors ORDER BY id DESC LIMIT 100'
  )->fetchAll();
} catch (Throwable $e) {
  $readFailed = true;
}
?>
<!doctype html>
<html lang="id">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Log Error</title>
  <link rel="icon" href="<?php echo e(favicon_url()); ?>">
  <link rel="stylesheet" href="<?php echo e(asset_url('assets/app.css')); ?>">
  <style><?php echo setting('custom_css', ''); ?></style>
</head>
<body>
<div class="container">
  <?php include __DIR__ . '/partials_sidebar.php'; ?>
  <div class="main">
    <div class="topbar">
      <button class="btn" data-toggle-sidebar type="button">Menu</button>
      <div class="badge">Log Error</div>
    </div>
    <div class="content">
      <div class="card">
        <h2>reCAPTCHA Pendaftaran Customer</h2>
        <?php if ($readFailed): ?>
          <p>Log error tidak dapat dibaca. Silakan periksa koneksi dan izin database.</p>
        <?php elseif (!$logs): ?>
          <p>Belum ada kegagalan reCAPTCHA yang tercatat.</p>
        <?php else: ?>
          <p>Menampilkan hingga 100 kejadian terbaru.</p>
          <div style="overflow-x:auto">
            <table class="table">
              <thead>
                <tr><th>Waktu</th><th>Sumber</th><th>Penyebab</th><th>Detail teknis</th></tr>
              </thead>
              <tbody>
                <?php foreach ($logs as $log): ?>
                  <tr>
                    <td><?php echo e($log['created_at']); ?></td>
                    <td><?php echo $log['source'] === 'browser' ? 'Browser' : 'Server'; ?></td>
                    <td><?php echo e($reasons[$log['reason']] ?? $log['reason']); ?></td>
                    <td><?php echo $log['details'] === '[]' ? '—' : e($log['details']); ?></td>
                  </tr>
                <?php endforeach; ?>
              </tbody>
            </table>
          </div>
        <?php endif; ?>
      </div>
    </div>
  </div>
</div>
<script defer src="<?php echo e(asset_url('assets/app.js')); ?>"></script>
</body>
</html>
