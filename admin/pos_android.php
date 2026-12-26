<?php
require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/csrf.php';
require_once __DIR__ . '/../core/permissions.php';
require_once __DIR__ . '/../core/pos_android_devices.php';

start_secure_session();
require_login();
if (!current_user_is_owner()) {
  http_response_code(403);
  exit('Forbidden');
}

$db = db();
$config = app_config()['pos_android'] ?? [];
$branches = array_column($db->query("SELECT id, branch_name, is_active FROM branches ORDER BY branch_name")->fetchAll(), null, 'id');
$users = array_column($db->query("SELECT id, username, name FROM users ORDER BY username")->fetchAll(), null, 'id');
$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
  csrf_check();
  $device = strtolower(trim(is_string($_POST['device_id'] ?? null) ? $_POST['device_id'] : ''));
  $branchId = filter_var($_POST['branch_id'] ?? null, FILTER_VALIDATE_INT);
  $enabled = ($_POST['enabled'] ?? '') === '1';
  $allUsers = ($_POST['access'] ?? '') === 'all';
  $postedUsers = $_POST['user_ids'] ?? [];
  $selected = [];
  if (!$allUsers && is_array($postedUsers)) {
    foreach ($postedUsers as $id) {
      $uid = filter_var($id, FILTER_VALIDATE_INT);
      if ($uid && isset($users[$uid])) $selected[$uid] = $uid;
    }
  }
  if (!pos_android_uuid($device)) {
    $error = 'Salin ID perangkat dari layar Aktivasi Kasir.';
  } elseif (!$branchId || !isset($branches[$branchId]) || ($enabled && !(int)$branches[$branchId]['is_active'])) {
    $error = 'Pilih cabang aktif untuk perangkat ini.';
  } elseif ($enabled && !$allUsers && !$selected) {
    $error = 'Pilih minimal satu pengguna atau gunakan akses semua pengguna internal.';
  } else {
    set_setting(POS_ANDROID_DEVICE_PREFIX . $device, json_encode([
      'branch_id' => $branchId, 'enabled' => $enabled, 'all_users' => $allUsers,
      'user_ids' => array_values($selected),
    ], JSON_THROW_ON_ERROR));
    redirect(base_url('admin/pos_android.php?device=' . urlencode($device) . '&saved=1'));
  }
}
$devices = pos_android_device_list($db, $config);
$editing = $_GET['device'] ?? '';
$editing = pos_android_uuid($editing) ? $editing : '';
$record = $devices[$editing] ?? [];
$all = $record['all_users'] ?? !$record;
$enabled = $record['enabled'] ?? true;
?>
<!doctype html>
<html lang="id">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>Perangkat POS Android</title>
  <link rel="stylesheet" href="<?= e(asset_url('assets/app.css')) ?>">
</head>
<body><div class="container">
  <?php include __DIR__ . '/partials_sidebar.php'; ?>
  <div class="main">
    <div class="topbar"><button class="btn" data-toggle-sidebar type="button">Menu</button></div>
    <main class="content">
      <h1>Perangkat POS Android</h1>
      <?php if ($error !== ''): ?><p role="alert"><?= e($error) ?></p><?php endif; ?>
      <?php if (($_GET['saved'] ?? '') === '1'): ?><p role="status">Pengaturan perangkat disimpan.</p><?php endif; ?>
      <div class="grid cols-2">
        <section class="card">
          <h2><?= $editing === '' ? 'Daftarkan perangkat' : 'Edit perangkat' ?></h2>
          <form method="post">
            <input type="hidden" name="_csrf" value="<?= e(csrf_token()) ?>">
            <div class="row"><label for="device_id">ID perangkat</label>
              <input id="device_id" name="device_id" value="<?= e($editing) ?>" maxlength="36" required <?= $editing !== '' ? 'readonly' : '' ?>>
            </div>
            <div class="row"><label for="branch_id">Cabang</label><select id="branch_id" name="branch_id" required>
              <option value="">Pilih cabang</option>
              <?php foreach ($branches as $id => $branch): ?>
                <option value="<?= (int)$id ?>" <?= (int)($record['branch_id'] ?? 0) === $id ? 'selected' : '' ?>>
                  <?= e($branch['branch_name']) ?><?= (int)$branch['is_active'] !== 1 ? ' (nonaktif)' : '' ?>
                </option>
              <?php endforeach; ?>
            </select></div>
            <div class="row"><label for="access">Akses kasir</label><select id="access" name="access">
              <option value="all" <?= $all ? 'selected' : '' ?>>Semua pengguna internal aktif</option>
              <option value="selected" <?= !$all ? 'selected' : '' ?>>Pengguna tertentu</option>
            </select></div>
            <div class="row"><label for="user_ids">Pengguna (jika akses tertentu)</label>
              <select id="user_ids" name="user_ids[]" multiple size="6">
                <?php foreach ($users as $id => $user): ?>
                  <option value="<?= (int)$id ?>" <?= in_array($id, $record['user_ids'] ?? [], true) ? 'selected' : '' ?>>
                    <?= e($user['username'] . ' · ' . $user['name']) ?>
                  </option>
                <?php endforeach; ?>
              </select>
            </div>
            <label><input type="checkbox" name="enabled" value="1" <?= $enabled ? 'checked' : '' ?>> Perangkat aktif</label>
            <div class="row"><button class="btn" type="submit">Simpan</button>
              <?php if ($editing !== ''): ?><a href="<?= e(base_url('admin/pos_android.php')) ?>">Daftarkan perangkat lain</a><?php endif; ?>
            </div>
          </form>
        </section>
        <section class="card">
          <h2>Perangkat terdaftar</h2>
          <?php if (!$devices): ?><p>Belum ada perangkat terdaftar.</p><?php endif; ?>
          <?php foreach ($devices as $id => $entry): ?>
            <p><a href="<?= e(base_url('admin/pos_android.php?device=' . urlencode($id))) ?>"><?= e($id) ?></a><br>
              <?= e($branches[$entry['branch_id'] ?? 0]['branch_name'] ?? 'Cabang tidak tersedia') ?> ·
              <?= ($entry['enabled'] ?? true) ? 'Aktif' : 'Nonaktif' ?> ·
              <?= ($entry['all_users'] ?? false) ? 'Semua pengguna aktif' : 'Pengguna tertentu' ?></p>
          <?php endforeach; ?>
        </section>
      </div>
    </main>
  </div>
</div><script src="<?= e(asset_url('assets/app.js')) ?>"></script></body>
</html>
