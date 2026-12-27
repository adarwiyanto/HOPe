<?php
declare(strict_types=1);

/** Requires a fresh, structure-only dump and both app/config and HTTP server on the same loopback fixture. */
$root = (string)getenv('HOPE_POS_FIXTURE_URL');
$config = require (string)getenv('HOPE_POS_FIXTURE_CONFIG');
$database = $config['db'];
if (!preg_match('~^http://127\.0\.0\.1:[0-9]+$~D', $root) || $database['host'] !== '127.0.0.1'
  || !preg_match('/^hope_pos_[a-z0-9_]+_test$/D', $database['name'])) {
  throw new RuntimeException('An isolated loopback POS fixture is required.');
}
$db = new PDO("mysql:host={$database['host']};port={$database['port']};dbname={$database['name']};charset=utf8mb4",
  $database['user'], $database['pass'], [PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION, PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC]);

function check(bool $ok, string $message): void {
  if (!$ok) throw new RuntimeException($message);
}

function request(string $action, array $data = [], int $expected = 200, ?string $proof = null,
                 ?string $deviceOverride = null, bool $tls = true): array {
  global $root, $token, $device;
  $raw = json_encode($data, JSON_THROW_ON_ERROR);
  $headers = ['Content-Type: application/json'];
  if ($tls) $headers[] = 'X-Forwarded-Proto: https';
  if (isset($token)) {
    $headers[] = 'Authorization: Bearer ' . $token;
    $headers[] = 'X-POS-Device: ' . ($deviceOverride ?? $device);
  }
  if ($proof !== null) {
    $boundary = bin2hex(random_bytes(16));
    $headers[0] = 'Content-Type: multipart/form-data; boundary=' . $boundary;
    $raw = "--$boundary\r\nContent-Disposition: form-data; name=\"payload\"\r\n\r\n$raw\r\n"
      . "--$boundary\r\nContent-Disposition: form-data; name=\"proof\"; filename=\"proof.png\"\r\n"
      . "Content-Type: image/png\r\n\r\n$proof\r\n--$boundary--\r\n";
  }
  $ctx = stream_context_create(['http' => ['method' => 'POST', 'header' => $headers,
    'content' => $raw, 'ignore_errors' => true, 'timeout' => 10]]);
  $body = file_get_contents("$root/api/pos_android.php?action=$action", false, $ctx);
  preg_match('/\s([0-9]{3})\s/', $http_response_header[0] ?? '', $status);
  check((int)($status[1] ?? 0) === $expected, "$action expected $expected, got " . ($status[1] ?? '?') . ' ' . substr((string)$body, 0, 300));
  return json_decode($body, true, 32, JSON_THROW_ON_ERROR);
}

function uuid(): string {
  $hex = bin2hex(random_bytes(16));
  return substr($hex, 0, 8) . '-' . substr($hex, 8, 4) . '-4' . substr($hex, 13, 3)
    . '-a' . substr($hex, 17, 3) . '-' . substr($hex, 20);
}

function by_id(array $rows, int $id): array {
  return array_column($rows, null, 'id')[$id];
}

function item(array $product, int $qty, string $bomVersion = ''): array {
  return ['product_id' => $product['id'], 'qty' => $qty, 'unit_minor' => $product['unit_minor'],
    'name' => $product['name'], 'policy_version' => $product['policy_version'], 'bom_version' => $bomVersion];
}

check((int)$db->query("SELECT COUNT(*) FROM products")->fetchColumn() === 0, 'Fixture must be empty.');
$device = array_key_first($config['pos_android']['devices']);
$password = bin2hex(random_bytes(16));
$db->exec("INSERT INTO branches (id,branch_code,branch_name) VALUES (1,'FIX','Cabang Uji'),(2,'SECOND','Cabang Lain')");
$db->exec("INSERT INTO roles (id,role_key,role_name,is_active) VALUES (1,'owner','Owner',1),(2,'kasir','Kasir',1)");
$db->exec("INSERT INTO role_permissions (role_id,menu_key,can_view,can_create) VALUES (2,'pos',1,0)");
$db->prepare("INSERT INTO users (id,username,name,role,role_id,password_hash) VALUES
  (1,'uji-pos','Kasir Uji','owner',1,?),(2,'uji-tanpa-hak','Kasir Terbatas','admin',2,?)")
  ->execute([password_hash($password, PASSWORD_DEFAULT), password_hash($password, PASSWORD_DEFAULT)]);
$db->exec("INSERT INTO settings (`key`,value) VALUES
  ('pos_autoproduction_enabled','1'),('loyalty_point_value','1000'),('loyalty_remainder_mode','carry')");
$db->exec("INSERT INTO product_categories (id,name) VALUES (1,'Menu'),(2,'Minuman')");
$db->exec("INSERT INTO products (id,name,category,price,product_type,track_stock,show_on_pos,show_on_landing,
  allow_bom,base_unit,sale_unit,sale_to_base_factor,image_path) VALUES
  (11,'Teh','Minuman',2500.25,'service',0,1,1,0,'gelas','gelas',1,'11111111111111111111111111111111.png'),
  (21,'Mie','Menu',7000.50,'finished_good',1,1,1,1,'porsi','paket',2,NULL),
  (31,'Tepung','Material',0,'raw_material',1,0,0,0,'g','g',1,NULL),
  (41,'Hadiah','Menu',0,'service',0,0,0,0,'pcs','pcs',1,NULL)");
$db->exec("INSERT INTO stock_ledger (branch_id,product_id,trans_type,ref_table,ref_id,qty_in) VALUES
  (1,31,'fixture','fixture',1,100),(2,31,'fixture','fixture',2,500)");
$db->exec("INSERT INTO bom_headers (id,branch_id,finished_product_id,bom_code,bom_name,yield_qty) VALUES (1,1,21,'MIE-1','Resep Mie',2)");
$db->exec("INSERT INTO bom_items (id,bom_id,material_product_id,qty_per_yield) VALUES (1,1,31,5)");
$db->exec("INSERT INTO customers (id,name,loyalty_points,loyalty_remainder) VALUES (1,'Pelanggan Uji',30,900)");
$db->exec("INSERT INTO loyalty_rewards (id,product_id,points_required) VALUES (1,41,5)");
$db->exec("INSERT INTO orders (id,order_code,customer_id) VALUES (1,'WEB-TEST',1),(2,'WEB-CONFLICT',1)");
$db->exec("INSERT INTO order_items (order_id,product_id,qty,price_each,subtotal)
  VALUES (1,21,1,7000.50,7000.50),(2,11,1,2500.25,2500.25)");

$credentials = ['device_id' => $device, 'username' => 'uji-pos', 'password' => $password];
request('login', $credentials, 400, tls: false);
request('login', array_replace($credentials, ['device_id' => uuid()]), 403);
request('login', array_replace($credentials, ['username' => 'uji-tanpa-hak']), 403);
request('initial', [], 401);
$login = request('login', $credentials);
$token = $login['token'];
$opname = [
  'report_id' => uuid(),
  'counted_at' => (new DateTimeImmutable('now', new DateTimeZone('Asia/Jakarta')))->format('Y-m-d H:i:s'),
  'items' => [['product_id' => 21, 'qty' => '3.5'], ['product_id' => 21, 'qty' => '0']],
  'note' => 'Hitung fisik uji',
];
request('stock_opname', $opname, 422);
array_pop($opname['items']);
$opname['items'][] = ['product_id' => 31, 'qty' => '0'];
$ledgerCount = (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn();
check(request('stock_opname', $opname)['report_id'] === $opname['report_id'], 'POS opname was accepted.');
check(request('stock_opname', $opname)['report_id'] === $opname['report_id'], 'Opname retry must be idempotent.');
request('stock_opname', array_replace($opname, ['note' => 'Berbeda']), 409);
$opnameRows = $db->query('SELECT * FROM pos_stock_opname_reports')->fetchAll();
check(count($opnameRows) === 1 && (int)$opnameRows[0]['branch_id'] === 1
  && json_decode($opnameRows[0]['items_json'], true)[0]['qty'] === '3.5'
  && (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn() === $ledgerCount,
  'Opname must save the physical count for the POS branch without posting inventory changes.');
request('initial', [], 401, deviceOverride: uuid());
$initial = request('initial');
check($initial['full'] && array_column($initial['products'], 'id') === [11, 21]
  && array_column($initial['categories'], 'name') === ['Menu', 'Minuman'], 'Initial catalog parity.');
check(array_column($initial['opname_products'], 'id') === [21, 31], 'Opname includes tracked materials outside the sales catalog.');
$tea = by_id($initial['products'], 11);
$noodle = by_id($initial['products'], 21);
$bomVersion = $initial['bom'][0]['version'];
$orders = array_column($initial['orders'], null, 'id');
check($tea['name'] === 'Teh' && $tea['category'] === 'Minuman' && $tea['unit_minor'] === 250025
  && str_contains($tea['image_url'], '/download.php?type=image&f=11111111111111111111111111111111.png')
  && !empty($tea['image_version']) && (float)$noodle['sale_to_base_factor'] === 2.0, 'Catalog attributes and official image.');
check(count($initial['stock']) === 1 && (float)$initial['stock'][0]['base_qty'] === 100.0, 'Stock is branch scoped.');
check(request('delta', ['cursor' => $initial['cursor']])['products'] === [], 'Unchanged catalog should be empty.');
$db->beginTransaction();
$db->exec("UPDATE products SET name='Temporary' WHERE id=11");
$db->rollBack();
check(request('delta', ['cursor' => $initial['cursor']])['cursor'] === $initial['cursor'], 'Rolled-back change must not publish.');
$db->exec("UPDATE products SET name='Teh Baru', image_path='22222222222222222222222222222222.png' WHERE id=11");
$db->exec("INSERT INTO products (id,name,category,price,product_type,track_stock) VALUES (51,'Uji Tambah','Menu',1.01,'service',0)");
$added = request('delta', ['cursor' => $initial['cursor']]);
check(array_column($added['products'], 'id') === [11, 51] && $added['products'][0]['name'] === 'Teh Baru'
  && $added['products'][0]['image_version'] !== $tea['image_version'], 'Insert, update and image replacement must publish.');
$db->exec("UPDATE products SET show_on_pos=0, show_on_landing=0, pos_deactivated_at=NOW() WHERE id=51");
$removed = request('delta', ['cursor' => $added['cursor']]);
check($removed['removed_product_ids'] === [51], 'Deactivation must publish a tombstone.');

$day = new DateTimeImmutable('yesterday 23:59:59', new DateTimeZone('Asia/Jakarta'));
$epoch = $day->getTimestamp();
$db->exec("UPDATE pos_android_grants SET issued_at=" . ($epoch - 60));
$sale = fn(array $lines, int $total, array $extra = []): array => $extra + [
  'sale_id' => uuid(), 'branch_id' => 1, 'cashier_id' => 1, 'occurred_at' => $epoch * 1000 + 123,
  'items' => $lines, 'total_minor' => $total, 'tender_minor' => $total, 'payment_method' => 'cash',
];

$gofood = $sale([item($tea, 2)], 500050, ['payment_method' => 'gofood']);
check(request('checkout', array_replace($gofood, ['tender_minor' => 600000]), 422)['error'] === 'INVALID_SALE',
  'GoFood tender must match the total.');
$posted = request('checkout', $gofood);
for ($i = 0; $i < 10; $i++) check(request('checkout', $gofood) === $posted, 'Replay changed result.');
check(request('checkout', array_replace($gofood, ['payment_method' => 'cash']), 409)['error'] === 'IDEMPOTENCY_CONFLICT',
  'Mutated replay not refused.');
$before = (int)$db->query("SELECT COUNT(*) FROM pos_android_operations")->fetchColumn();
$db->exec("UPDATE products SET price=2600.25 WHERE id=11");
check(request('checkout', $sale([item($tea, 1)], 250025), 409)['error'] === 'PRICE_CONFLICT', 'Stale price conflict.');
$db->exec("UPDATE products SET price=2500.25 WHERE id=11");
$db->exec("UPDATE bom_items SET qty_per_yield=6 WHERE id=1");
check(request('checkout', $sale([item($noodle, 1, $bomVersion)], 700050), 409)['error'] === 'BOM_CONFLICT', 'Stale BOM conflict.');
$bomVersion = request('initial')['bom'][0]['version'];
check(request('checkout', $sale([item($noodle, 500, $bomVersion)], 350025000), 409)['error'] === 'STOCK_CONFLICT',
  'Insufficient material must reject atomically.');
check((int)$db->query("SELECT COUNT(*) FROM pos_android_operations")->fetchColumn() === $before, 'Failed operations left idempotency rows.');
$db->exec("UPDATE orders SET status='processing' WHERE id=2");
check(request('checkout', $sale([item($tea, 1)], 250025, ['order_id' => 2, 'order_version' => $orders[2]['version']]), 409)['error']
  === 'ORDER_CONFLICT', 'Web claim must prevent stale order checkout.');

$proof = base64_decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', true);
foreach ([$tea, $added['products'][0]] as $catalogItem) {
  $file = $catalogItem['image_path'];
  $path = rtrim((string)getenv('HOPE_UPLOAD_BASE'), '/\\') . '/images/' . $file;
  check(file_put_contents($path, $proof) === strlen($proof), 'Could not create synthetic catalog image.');
  check(file_get_contents($catalogItem['image_url']) === $proof, 'Catalog URL did not return the official image bytes.');
}
$qris = $sale([item($noodle, 1, $bomVersion)], 700050, [
  'payment_method' => 'qris', 'order_id' => 1, 'order_version' => $orders[1]['version'],
  'rewards' => [['id' => 1, 'product_id' => 41, 'qty' => 2, 'points_required' => 5]],
]);
$db->exec("UPDATE customers SET loyalty_points=1 WHERE id=1");
check(request('checkout', $qris, 409)['error'] === 'LOYALTY_CONFLICT', 'Insufficient points must reject.');
check((int)$db->query("SELECT COUNT(*) FROM production_headers")->fetchColumn() === 0, 'Rejected loyalty posted production.');
$db->exec("UPDATE customers SET loyalty_points=30 WHERE id=1");
$paid = request('checkout', $qris, 200);
check((int)$db->query("SELECT COUNT(*) FROM sales WHERE payment_method='qris' AND payment_proof_path IS NOT NULL")->fetchColumn() === 0,
  'QRIS without a photo should post without a proof path.');
check(request('checkout', $qris, 200) === $paid, 'QRIS replay changed result.');
check((int)$db->query("SELECT COUNT(*) FROM production_headers WHERE status='posted'")->fetchColumn() === 1
  && (int)$db->query("SELECT COUNT(*) FROM sales_production_links")->fetchColumn() === 1, 'BOM production/link duplicated or absent.');
check((float)$db->query("SELECT SUM(qty_in-qty_out) FROM stock_ledger WHERE branch_id=1 AND product_id=31")->fetchColumn() === 94.0,
  'Wrong BOM material usage for base conversion.');
check((int)$db->query("SELECT loyalty_points FROM customers WHERE id=1")->fetchColumn() === 27
  && (int)$db->query("SELECT loyalty_remainder FROM customers WHERE id=1")->fetchColumn() === 901, 'Loyalty calculation or replay mismatch.');
check($db->query("SELECT status FROM orders WHERE id=1")->fetchColumn() === 'completed', 'Order was not completed.');

$dayText = $day->format('Y-m-d');
$saleDelta = request('delta', ['cursor' => $removed['cursor']]);
check(in_array($dayText, $saleDelta['report_days'], true) && $saleDelta['orders'] === [],
  'Offline checkout must publish the original report date and remove completed orders from pending.');
$report = request('report', ['date' => $dayText]);
check($report['summary']['net_minor'] === 1200100 && $report['summary']['active'] === 2, 'Business-day totals must use original time.');
check($report['summary']['payments_minor']['gofood'] === 500050 && $report['summary']['payments_minor']['qris'] === 700050,
  'GoFood and QRIS must have separate totals.');
check(request('report', ['date' => $day->modify('+1 day')->format('Y-m-d')])['summary']['net_minor'] === 0, 'Offline sale leaked into sync date.');
check((int)$db->query("SELECT MIN(UNIX_TIMESTAMP(sold_at)) FROM sales")->fetchColumn() === $epoch, 'Original transaction timestamp lost.');
check((int)$db->query("SELECT MIN(pos_occurred_at_ms) FROM sales")->fetchColumn() === $epoch * 1000 + 123,
  'Original Android timestamp precision lost.');

$revise = ['operation_id' => uuid(), 'transaction_code' => $posted['transaction_code'], 'reason' => 'Jumlah semula keliru',
  'items' => [['product_id' => 11, 'qty' => 1]]];
$revised = request('revise', $revise);
check(request('revise', $revise) === $revised, 'Revision replay changed result.');
$revisedMethod = $db->prepare('SELECT payment_method FROM sales WHERE transaction_code=? LIMIT 1');
$revisedMethod->execute([$revised['transaction_code']]);
check($revisedMethod->fetchColumn() === 'gofood', 'Sale revision lost the GoFood method.');
$receipts = ['receipt_codes' => [$posted['transaction_code'], $paid['transaction_code']]];
check(request('reconcile_sales', $receipts)['inactive_receipt_codes'] === [], 'Active revision was treated as inactive.');
$return = ['operation_id' => uuid(), 'transaction_code' => $revised['transaction_code'], 'reason' => 'Barang dikembalikan'];
$returned = request('return', $return);
check(request('return', $return) === $returned, 'Return replay changed result.');
check(request('reconcile_sales', $receipts)['inactive_receipt_codes'] === [$posted['transaction_code']],
  'Returned sale did not reconcile by original receipt.');
check(request('report', ['date' => $dayText])['summary']['net_minor'] === 700050, 'Report missed revision/return.');

$webSession = json_decode(file_get_contents("$root/fixture-web-session.php"), true, 16, JSON_THROW_ON_ERROR);
$headers = ['Cookie: ' . $webSession['cookie'], 'User-Agent: HOPePOSAndroidWebView',
  'Content-Type: application/x-www-form-urlencoded'];
$web = static function (string $path, ?array $fields = null) use ($root, $headers, $webSession): string {
  $http = ['method' => $fields === null ? 'GET' : 'POST', 'header' => $headers, 'ignore_errors' => true, 'follow_location' => 0];
  if ($fields !== null) $http['content'] = http_build_query($fields + ['_csrf' => $webSession['csrf']]);
  return file_get_contents($root . $path, false, stream_context_create(['http' => $http]));
};
check(str_contains($web('/pos/index.php'), 'Teh Baru'), 'WebView POS catalog did not render.');
$web('/pos/index.php', ['action' => 'add', 'product_id' => 11]);
$web('/pos/index.php', ['action' => 'checkout', 'payment_method' => 'gofood']);
check((int)$db->query("SELECT COUNT(*) FROM sales WHERE transaction_code LIKE 'TRX-%' AND payment_method='gofood'")->fetchColumn() === 1,
  'Legacy WebView GoFood checkout did not post through the shared service.');
check(str_contains($web('/pos/index.php'), 'Pembayaran: GoFood'), 'Web POS receipt did not display GoFood.');
$legacyReport = $web('/pos/report.php?date=' . $dayText);
check(str_contains($legacyReport, 'data-is-android-app="1"')
  && str_contains($legacyReport, 'data-document-type="sales_report"')
  && str_contains($legacyReport, 'PENJUALAN BERSIH'), 'Legacy WebView report payload unavailable.');
$adminReport = $web('/admin/pos_daily_report.php?branch_id=1&date=' . $dayText . '&close=1');
$latestReport = request('report', ['date' => $dayText]);
check(str_contains($adminReport, 'Kembali ke Penjualan') && !str_contains($adminReport, 'Selesaikan &amp; Logout')
  && str_contains($adminReport, '"total_minor":' . $latestReport['summary']['net_minor']),
  'Admin date filter must display the same daily totals as Android without exposing a logout action.');
check(str_contains($web('/admin/stock_opname.php?branch_id=1'), 'Hitung fisik uji')
  && !str_contains($web('/admin/stock_opname.php?branch_id=2'), 'Hitung fisik uji'), 'POS opname must appear on its own branch report.');
$closing = $web('/pos/report.php?close=1');
check(str_contains($closing, 'Selesaikan &amp; Logout'), 'Legacy WebView closing report did not render.');
try {
  $db->exec("DELETE FROM products WHERE id=11");
  throw new RuntimeException('Hard delete unexpectedly succeeded.');
} catch (PDOException $error) {
  check($error->getCode() === '45000', 'Unexpected error on guarded product delete.');
}
$db->exec("UPDATE products SET show_on_pos=0, show_on_landing=0 WHERE id=11");
check((int)$db->query("SELECT COUNT(*) FROM sales WHERE product_id=11")->fetchColumn() === 3, 'Soft deletion damaged sales history.');
$deviceAdmin = '/admin/pos_android.php';
check(str_contains($web($deviceAdmin), 'Perangkat POS Android'), 'Owner could not open the enrollment menu.');
$web($deviceAdmin, ['device_id' => $device, 'branch_id' => 1, 'enabled' => 1, 'access' => 'all']);
check(str_contains($web($deviceAdmin . '?device=' . $device), 'Semua pengguna internal aktif'), 'Owner cannot manage device access.');
$secondCredentials = array_replace($credentials, ['username' => 'uji-tanpa-hak']);
$db->exec("UPDATE role_permissions rp JOIN users u ON u.role_id=rp.role_id
  SET rp.can_create=0 WHERE u.id=2 AND rp.menu_key='pos'");
$db->exec("UPDATE role_permissions rp JOIN users u ON u.role_id=rp.role_id
  SET rp.can_edit=0 WHERE u.id=2 AND rp.menu_key='sales'");
$secondLogin = request('login', $secondCredentials);
check($secondLogin['cashier_id'] === 2 && !$secondLogin['can_edit_sales'], 'All internal users can check out without sales edit access.');
$token = $secondLogin['token'];
request('initial');
$web($deviceAdmin, ['device_id' => $device, 'branch_id' => 1, 'enabled' => 1, 'access' => 'selected', 'user_ids' => [1]]);
request('initial', [], 401);
request('login', $secondCredentials, 403);
$token = request('login', $credentials)['token'];
$web($deviceAdmin, ['device_id' => $device, 'branch_id' => 1, 'access' => 'all']);
request('initial', [], 401);
check(request('login', $credentials, 403)['error'] === 'DEVICE_NOT_ENROLLED', 'Disabled device fell back to config.');
$web($deviceAdmin, ['device_id' => $device, 'branch_id' => 1, 'enabled' => 1, 'access' => 'all']);
$token = request('login', $credentials)['token'];
$db->exec("UPDATE users SET email='owner@example.test' WHERE id=1");
$db->exec("UPDATE users SET role='pegawai', email='staff@example.test' WHERE id=2");
$db->prepare("UPDATE customers SET username='pelanggan-uji', email='customer@example.test',
  phone='0812-1111-2222', gender='male', birth_date='1990-05-05', password_hash=? WHERE id=1")
  ->execute([password_hash($password, PASSWORD_DEFAULT)]);
$db->exec("INSERT INTO settings (`key`,value) VALUES
  ('smtp_host','127.0.0.1'),('smtp_port'," . (int)getenv('HOPE_FIXTURE_SMTP_PORT') . "),
  ('smtp_secure','none'),('smtp_user','fixture'),('smtp_pass','fixture'),('smtp_from_email','local@example.test'),
  ('recaptcha_site_key','fixture-key'),('recaptcha_secret_key','fixture-secret')
  ON DUPLICATE KEY UPDATE value=VALUES(value)");

function browser(): Closure {
  global $root;
  $cookies = [];
  $csrf = '';
  return static function (string $path, ?array $fields = null) use ($root, &$cookies, &$csrf): array {
    $headers = ['Content-Type: application/x-www-form-urlencoded'];
    if ($cookies) $headers[] = 'Cookie: ' . implode('; ', $cookies);
    $http = ['method' => $fields === null ? 'GET' : 'POST', 'header' => $headers,
      'ignore_errors' => true, 'follow_location' => 0, 'timeout' => 10];
    if ($fields !== null) $http['content'] = http_build_query($fields + ['_csrf' => $csrf]);
    $body = file_get_contents($root . $path, false, stream_context_create(['http' => $http]));
    $location = '';
    foreach ($http_response_header ?? [] as $header) {
      if (preg_match('/^Set-Cookie: ([^=;]+)=[^;]*/i', $header, $match)) {
        $cookies[$match[1]] = substr($match[0], strlen('Set-Cookie: '));
      }
      if (str_starts_with(strtolower($header), 'location: ')) $location = substr($header, 10);
    }
    if (preg_match('/name="_csrf" value="([^"]+)"/', (string)$body, $match)) $csrf = $match[1];
    preg_match('/\s([0-9]{3})\s/', $http_response_header[0] ?? '', $status);
    return [(int)($status[1] ?? 0), $location, (string)$body];
  };
}

function web_login(Closure $client, string $identifier, string $password, string $target): void {
  $client('/auth.php');
  [$status, $location] = $client('/auth.php', ['action' => 'login', 'username' => $identifier, 'password' => $password]);
  check($status === 302 && str_ends_with($location, $target), "Unexpected login destination for $identifier ($status, $location).");
}

function received_code(string $to): string {
  $mail = file_get_contents((string)getenv('HOPE_FIXTURE_MAIL'));
  check(str_contains($mail, 'To: <' . $to . '>') && preg_match('/Kode verifikasi Anda: ([0-9]{6})/', $mail, $match) === 1,
    'Missing expected verification email in local SMTP capture.');
  return $match[1];
}

check(str_ends_with(browser()('/adm.php')[1], '/auth.php'), 'Browser admin entry did not use unified login.');
check(str_ends_with(browser()('/install/index.php')[1], '../adm.php'), 'Installer reopened despite a configured site.');
web_login(browser(), 'uji-tanpa-hak', $password, '/pos/index.php');
foreach (['uji-pos', 'OWNER@EXAMPLE.TEST'] as $identifier) {
  web_login(browser(), $identifier, $password, '/admin/dashboard.php');
}
foreach (['pelanggan-uji', 'customer@example.test'] as $identifier) {
  web_login(browser(), $identifier, $password, '/customer.php');
}
$db->exec("UPDATE customers SET email='owner@example.test' WHERE id=1");
foreach (['employee' => '/admin/dashboard.php', 'customer' => '/customer.php'] as $type => $target) {
  $client = browser();
  $client('/auth.php');
  $loginForm = ['action' => 'login', 'username' => 'owner@example.test', 'password' => $password];
  [$status, , $body] = $client('/auth.php', $loginForm);
  check($status === 200 && str_contains($body, 'name="account_type"'), 'Shared email did not prompt for account type.');
  [, $location] = $client('/auth.php', $loginForm + ['account_type' => $type]);
  check(str_ends_with($location, $target), 'Shared email routed to the wrong account.');
}
$registration = browser();
$registration('/auth.php?tab=register');
$register = ['action' => 'register', 'name' => 'Pelanggan Baru', 'username' => 'pelanggan-baru',
  'email' => 'staff@example.test', 'phone' => '081333344455', 'password' => $password,
  'password_confirm' => $password, 'gender' => 'other', 'birth_date' => '1995-03-01',
  'g-recaptcha-response' => 'fixture-token'];
[, , $body] = $registration('/auth.php', $register);
check(str_contains($body, 'confirm_register') && (int)$db->query('SELECT COUNT(*) FROM customers')->fetchColumn() === 1,
  'Registration created a customer before verifying the shared staff email.');
[, $location] = $registration('/auth.php', ['action' => 'confirm_register', 'code' => received_code('staff@example.test')]);
check(str_ends_with($location, '/customer.php') && (int)$db->query('SELECT COUNT(*) FROM customers')->fetchColumn() === 2,
  'Verified shared staff email did not create a customer.');
$duplicate = browser();
$duplicate('/auth.php?tab=register');
$duplicate('/auth.php', array_replace($register, ['username' => 'duplikat-uji', 'phone' => '081222233344']));
[, , $body] = $duplicate('/auth.php', ['action' => 'confirm_register', 'code' => received_code('staff@example.test')]);
check(str_contains($body, 'Email telah terdaftar') && (int)$db->query('SELECT COUNT(*) FROM customers')->fetchColumn() === 2,
  'Registration duplicated a customer after email verification.');

$customer = browser();
web_login($customer, 'pelanggan-uji', $password, '/customer.php');
[, , $body] = $customer('/customer.php');
check(str_contains($body, '27 poin'), 'Customer point balance is missing.');
$profile = ['action' => 'save_profile', 'name' => 'Nama Baru', 'username' => 'nama-baru',
  'phone' => '081244455566', 'email' => 'owner@example.test', 'gender' => 'female', 'birth_date' => '1991-03-05'];
foreach ([
  ['username' => 'uji-pos'], ['username' => 'pelanggan-baru'], ['phone' => '+62 813-3334-4455'],
  ['email' => 'staff@example.test'],
] as $collision) {
  [$status] = $customer('/customer.php', array_replace($profile, $collision));
  check($status === 200 && $db->query('SELECT username FROM customers WHERE id=1')->fetchColumn() === 'pelanggan-uji',
    'Profile accepted a duplicate identity field.');
}
check($customer('/customer.php', $profile)[0] === 302, 'Profile edit did not save.');
check($db->query('SELECT name FROM customers WHERE id=1')->fetchColumn() === 'Nama Baru'
  && $db->query('SELECT username FROM customers WHERE id=1')->fetchColumn() === 'nama-baru'
  && $db->query('SELECT phone FROM customers WHERE id=1')->fetchColumn() === '081244455566'
  && $db->query('SELECT gender FROM customers WHERE id=1')->fetchColumn() === 'female'
  && $db->query('SELECT birth_date FROM customers WHERE id=1')->fetchColumn() === '1991-03-05', 'Profile fields did not persist.');
$customer('/customer.php', array_replace($profile, ['email' => 'new@example.test']));
check($db->query('SELECT email FROM customers WHERE id=1')->fetchColumn() === 'owner@example.test', 'Email changed before verification.');
$code = received_code('new@example.test');
$wrong = $code === '000000' ? '111111' : '000000';
check(str_contains($customer('/customer.php', ['action' => 'confirm_email', 'code' => $wrong])[2], 'Kode verifikasi salah'),
  'Wrong email code was accepted.');
check($customer('/customer.php', ['action' => 'confirm_email', 'code' => $code])[0] === 302, 'Valid email code was not accepted.');
web_login(browser(), 'new@example.test', $password, '/customer.php');

$admin = browser();
$roleId = $db->query("SELECT id FROM roles WHERE role_key='admin'")->fetchColumn();
$db->prepare("INSERT INTO users (username,name,role,role_id,password_hash) VALUES ('admin-fixture','Admin Uji','admin',?,?)")
  ->execute([$roleId, password_hash($password, PASSWORD_DEFAULT)]);
web_login($admin, 'admin-fixture', $password, '/admin/dashboard.php');
$owner = browser();
web_login($owner, 'uji-pos', $password, '/admin/dashboard.php');
$customerUpdate = ['action' => 'update_customer', 'customer_id' => 1, 'name' => 'Koreksi Uji',
  'username' => 'koreksi-uji', 'points' => 35];
$admin('/admin/sales.php');
foreach ([$admin, $customer] as $nonOwner) {
  check($nonOwner('/admin/customers.php')[0] === 403, 'Non-owner could open customer list.');
  check($nonOwner('/admin/customers.php', $customerUpdate)[0] === 403, 'Non-owner could submit customer update directly.');
}
check(str_contains($owner('/admin/customers.php')[2], 'Nama Baru') && $owner('/admin/customers.php', $customerUpdate)[0] === 302,
  'Owner could not save customer correction.');
check((int)$db->query('SELECT loyalty_points FROM customers WHERE id=1')->fetchColumn() === 35
  && $db->query('SELECT username FROM customers WHERE id=1')->fetchColumn() === 'koreksi-uji'
  && $db->query('SELECT name FROM customers WHERE id=1')->fetchColumn() === 'Koreksi Uji', 'Owner correction did not persist.');
echo "Unified login, shared-email registration, customer profile, SMTP verification and owner permissions passed.\n";

$cancelSale = ['action' => 'delete', 'transaction_code' => $paid['transaction_code']];
$denied = $admin('/admin/sales.php', $cancelSale);
check($denied[0] === 403, 'Non-owner sale cancellation request was not refused.');
check($db->query("SELECT status FROM orders WHERE id=1")->fetchColumn() === 'completed', 'Non-owner cancelled a sale.');
check(str_contains($owner('/admin/sales.php?detail=' . urlencode($revised['transaction_code']))[2], 'GoFood'),
  'Sale detail did not display GoFood.');
$dashboard = '/admin/dashboard.php?range=yesterday';
check(preg_match('~Omzet</h4>\s*<div[^>]*>Rp 7\.000,5</div>~', $owner($dashboard)[2]) === 1,
  'Owner dashboard did not include the active checkout before cancellation.');
$movementCount = (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn();
$db->exec("CREATE TRIGGER fixture_cancel_failure BEFORE INSERT ON sale_cancellations FOR EACH ROW
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture rollback'");
check($owner('/admin/sales.php', $cancelSale)[0] === 200, 'Forced failure did not reach the rollback path.');
$db->exec('DROP TRIGGER fixture_cancel_failure');
check((int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn() === $movementCount
  && $db->query('SELECT status FROM orders WHERE id=1')->fetchColumn() === 'completed'
  && (int)$db->query('SELECT loyalty_points FROM customers WHERE id=1')->fetchColumn() === 35
  && (int)$db->query("SELECT COUNT(*) FROM production_headers WHERE status='posted'")->fetchColumn() === 1
  && request('report', ['date' => $dayText])['summary']['net_minor'] === 700050, 'Cancellation failure left partial writes.');

check($owner('/admin/sales.php', $cancelSale)[0] === 302, 'Owner could not cancel the checkout.');
check(request('reconcile_sales', $receipts)['inactive_receipt_codes'] === $receipts['receipt_codes'],
  'Deleted sale did not reconcile by original receipt.');
check((int)$db->query('SELECT needs_points_review FROM sale_cancellations')->fetchColumn() === 0, 'Complete point snapshots were flagged.');
check((int)$db->query('SELECT loyalty_points FROM customers WHERE id=1')->fetchColumn() === 38
  && (int)$db->query('SELECT loyalty_remainder FROM customers WHERE id=1')->fetchColumn() === 900, 'Cancellation reversed the wrong loyalty effects.');
check($db->query('SELECT status FROM orders WHERE id=1')->fetchColumn() === 'cancelled'
  && (int)$db->query("SELECT COUNT(*) FROM production_headers WHERE status='cancelled'")->fetchColumn() === 1,
  'Linked order or production was not cancelled.');
check((float)$db->query('SELECT SUM(qty_in-qty_out) FROM stock_ledger WHERE branch_id=1 AND product_id=31')->fetchColumn() === 100.0
  && (float)$db->query('SELECT SUM(qty_in-qty_out) FROM stock_ledger WHERE branch_id=1 AND product_id=21')->fetchColumn() === 0.0,
  'Cancellation did not restore BOM material and finished stock.');
check(request('report', ['date' => $dayText])['summary']['net_minor'] === 0
  && in_array($dayText, request('delta', ['cursor' => $saleDelta['cursor']])['report_days'], true), 'Cancellation did not update reporting.');
check(preg_match('~Omzet</h4>\s*<div[^>]*>Rp 0(?:,0)?</div>~', $owner($dashboard)[2]) === 1,
  'Owner dashboard still included cancelled sales or archived revisions.');
$movementCount = (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn();
check($owner('/admin/sales.php', $cancelSale)[0] === 200 && request('checkout', $qris, 200) === $paid,
  'Repeat deletion or POS replay did not return the expected result.');
$stillDeleted = $db->prepare('SELECT COUNT(*) FROM sales WHERE transaction_code=?');
$stillDeleted->execute([$paid['transaction_code']]);
check((int)$stillDeleted->fetchColumn() === 0 && (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn() === $movementCount,
  'Deletion or sync replay restored the sale or duplicated stock movements.');
$db->prepare('DELETE FROM pos_android_operations WHERE operation_id=?')->execute([$qris['sale_id']]);
check(request('checkout', $qris, 409)['error'] === 'SALE_CANCELLED'
  && (int)$db->query('SELECT COUNT(*) FROM stock_ledger')->fetchColumn() === $movementCount,
  'Cancellation marker did not protect a sale with a missing sync receipt.');
$db->exec("INSERT INTO sales (product_id, qty, total, customer_id) VALUES (11,1,1500,1)");
$legacy = (int)$db->lastInsertId();
check($owner('/admin/sales.php', ['action' => 'delete', 'transaction_code' => 'LEGACY-' . $legacy, 'sale_id' => $legacy])[0] === 302,
  'Could not cancel a legacy sale without a transaction code.');
check((int)$db->query("SELECT COUNT(*) FROM sale_cancellations WHERE needs_points_review=1 AND customer_id=1")->fetchColumn() === 1
  && str_contains($owner('/admin/sales.php')[2], 'LEGACY-' . $legacy), 'Incomplete legacy loyalty history was not surfaced.');
echo "Owner cancellation, atomic rollback, BOM stock, points, sales reports and POS replay passed.\n";

$db->exec("UPDATE branches SET is_active=0 WHERE id=1");
request('delta', ['cursor' => $added['cursor']], 401);
echo "POS Android offline integration passed (MariaDB dump baseline).\n";
