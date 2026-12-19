<?php
require_once __DIR__ . '/../core/functions.php';
require_once __DIR__ . '/../core/security.php';
require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/permissions.php';
start_secure_session();
require_login();
require_menu_access('pos');
if ($_SERVER['REQUEST_METHOD'] !== 'POST') {
  redirect(base_url('pos/report.php?close=1'));
  exit;
}
csrf_check();
if (!empty($_SESSION['pos_cart']) || !empty($_SESSION['pos_reward_cart']) || !empty($_SESSION['pos_order_id'])) {
  $_SESSION['pos_notice'] = 'Selesaikan atau batalkan transaksi aktif sebelum tutup kasir.';
  redirect(base_url('pos/index.php'));
  exit;
}
logout();
redirect(base_url('index.php'));
