<?php
declare(strict_types=1);

require_once __DIR__ . '/../core/auth.php';
require_once __DIR__ . '/../core/permissions.php';
require_once __DIR__ . '/../core/pos_android_devices.php';
require_once __DIR__ . '/../core/pos_android_sync.php';
require_once __DIR__ . '/../core/sales_revision.php';
require_once __DIR__ . '/../core/sale_cancellation.php';
require_once __DIR__ . '/../core/pos_daily_report.php';

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store');

final class PosAndroidRequestError extends RuntimeException {}

function pos_android_require(bool $ok, int $httpStatus, string $code): void {
  if (!$ok) throw new PosAndroidRequestError($code, $httpStatus);
}

function pos_android_tls(array $config): bool {
  if (in_array(strtolower((string)($_SERVER['HTTPS'] ?? '')), ['on', '1'], true)) return true;
  $proxy = $config['tls_proxy_ip'] ?? null;
  return is_string($proxy) && filter_var($proxy, FILTER_VALIDATE_IP) !== false
    && ($_SERVER['REMOTE_ADDR'] ?? null) === $proxy && ($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? null) === 'https';
}

function pos_android_authorized(array $entry, int $uid): bool {
  $allUsers = ($entry['all_users'] ?? false) === true;
  if (!$allUsers && !in_array($uid, (array)($entry['user_ids'] ?? []), true)) return false;
  $stmt = db()->prepare("SELECT u.role_id, u.role, r.is_active FROM users u LEFT JOIN roles r ON r.id=u.role_id WHERE u.id=?");
  $stmt->execute([$uid]);
  $user = $stmt->fetch();
  if (!$user) return false;
  $active = $user['role_id'] ? (int)$user['is_active'] === 1
    : (int)(role_by_key(normalize_role_key($user['role']))['is_active'] ?? 0) === 1;
  return $active && ($allUsers || (has_menu_access($uid, 'pos', 'view') && has_menu_access($uid, 'pos', 'create')));
}

function pos_android_login(PDO $db, array $input, array $config): array {
  $device = $input['device_id'] ?? null;
  $username = $input['username'] ?? null;
  $password = $input['password'] ?? null;
  pos_android_require(pos_android_uuid($device), 403, 'DEVICE_NOT_ENROLLED');
  $entry = pos_android_enrollment($db, $config, $device);
  pos_android_require(is_int($entry['branch_id'] ?? null) && $entry['branch_id'] > 0, 403, 'DEVICE_NOT_ENROLLED');
  pos_android_require(is_string($username) && $username !== '' && strlen($username) <= 150
    && is_string($password) && $password !== '' && strlen($password) <= 256, 422, 'INVALID_CREDENTIALS');
  $rateId = (string)($_SERVER['REMOTE_ADDR'] ?? 'unknown') . '|' . strtolower($username);
  pos_android_require(rate_limit_check('pos_android_login', $rateId), 429, 'LOGIN_RATE_LIMIT');
  $query = $db->prepare("SELECT id, name, password_hash FROM users WHERE username=? LIMIT 1");
  $query->execute([$username]);
  $operator = $query->fetch();
  if (!$operator || !password_verify($password, $operator['password_hash'])) {
    rate_limit_record('pos_android_login', $rateId);
    throw new PosAndroidRequestError('INVALID_CREDENTIALS', 401);
  }
  $uid = (int)$operator['id'];
  pos_android_require(pos_android_authorized($entry, $uid), 403, 'OPERATOR_NOT_ENROLLED');
  $branch = $db->prepare("SELECT branch_name FROM branches WHERE id=? AND is_active=1");
  $branch->execute([$entry['branch_id']]);
  $branchName = $branch->fetchColumn();
  pos_android_require(is_string($branchName), 403, 'BRANCH_UNAVAILABLE');
  rate_limit_clear('pos_android_login', $rateId);

  $token = bin2hex(random_bytes(32));
  $now = time();
  $offlineUntil = $now + $config['offline_seconds'];
  $db->prepare("INSERT INTO pos_android_grants
    (token_hash, device_id, user_id, branch_id, password_fingerprint, issued_at, offline_until, expires_at)
    VALUES (?,?,?,?,?,?,?,?)")->execute([hash('sha256', $token), $device, $uid, $entry['branch_id'],
      hash('sha256', $operator['password_hash']), $now, $offlineUntil, $now + $config['sync_seconds']]);
  return ['token' => $token, 'cashier_id' => $uid, 'cashier_name' => $operator['name'],
    'branch_id' => $entry['branch_id'], 'branch_name' => $branchName, 'server_time' => $now,
    'offline_until' => $offlineUntil, 'can_edit_sales' => has_menu_access($uid, 'sales', 'edit')];
}

function pos_android_grant(PDO $db, array $config): array {
  $authorization = (string)($_SERVER['HTTP_AUTHORIZATION'] ?? $_SERVER['REDIRECT_HTTP_AUTHORIZATION'] ?? '');
  $device = $_SERVER['HTTP_X_POS_DEVICE'] ?? null;
  pos_android_require(pos_android_uuid($device)
    && preg_match('/^Bearer ([a-f0-9]{64})$/D', $authorization, $token) === 1, 401, 'AUTH_REQUIRED');
  $query = $db->prepare("SELECT g.*, u.name AS cashier_name, u.password_hash FROM pos_android_grants g
    JOIN users u ON u.id=g.user_id JOIN branches b ON b.id=g.branch_id AND b.is_active=1
    WHERE token_hash=? AND device_id=? AND expires_at>?");
  $query->execute([hash('sha256', $token[1]), $device, time()]);
  $grant = $query->fetch();
  $entry = pos_android_enrollment($db, $config, $device);
  pos_android_require($grant && ($entry['branch_id'] ?? null) === (int)$grant['branch_id']
    && hash_equals($grant['password_fingerprint'], hash('sha256', $grant['password_hash']))
    && pos_android_authorized($entry, (int)$grant['user_id']), 401, 'AUTH_REQUIRED');
  return $grant;
}

/** A completed operation and its result are committed with the business writes. */
function pos_android_operation(PDO $db, array $grant, string $id, string $hash, string $code, callable $post): string {
  $db->exec("SET TRANSACTION ISOLATION LEVEL READ COMMITTED");
  $db->beginTransaction();
  try {
    $lock = $db->prepare("INSERT INTO pos_android_operations
      (operation_id, device_id, user_id, branch_id, payload_hash, transaction_code) VALUES (?,?,?,?,?,?)");
    try {
      $lock->execute([$id, $grant['device_id'], $grant['user_id'], $grant['branch_id'], $hash, $code]);
    } catch (PDOException $error) {
      if ((int)($error->errorInfo[1] ?? 0) !== 1062) throw $error;
      $receipt = $db->prepare("SELECT * FROM pos_android_operations WHERE operation_id=? FOR UPDATE");
      $receipt->execute([$id]);
      $previous = $receipt->fetch();
      pos_android_require($previous && hash_equals($previous['payload_hash'], $hash)
        && $previous['device_id'] === $grant['device_id'] && (int)$previous['user_id'] === (int)$grant['user_id']
        && (int)$previous['branch_id'] === (int)$grant['branch_id'], 409, 'IDEMPOTENCY_CONFLICT');
      // Owner cancellation preserves this receipt so a retry cannot post the sale again.
      $db->commit();
      return $previous['transaction_code'];
    }
    $result = $post();
    if ($code !== $result) {
      $db->prepare("UPDATE pos_android_operations SET transaction_code=? WHERE operation_id=?")->execute([$result, $id]);
    }
    $db->commit();
    return $result;
  } catch (Throwable $error) {
    if ($db->inTransaction()) $db->rollBack();
    throw $error;
  }
}

function pos_android_checkout(PDO $db, array $grant, array $input, string $raw): array {
  $id = $input['sale_id'] ?? null;
  $time = $input['occurred_at'] ?? null;
  $lines = $input['items'] ?? null;
  $rewards = $input['rewards'] ?? [];
  $tender = $input['tender_minor'] ?? null;
  $total = $input['total_minor'] ?? null;
  $method = $input['payment_method'] ?? 'cash';
  $orderId = $input['order_id'] ?? 0;
  $branchId = (int)$grant['branch_id'];
  $userId = (int)$grant['user_id'];
  pos_android_require(pos_android_uuid($id) && ($input['branch_id'] ?? null) === $branchId
    && ($input['cashier_id'] ?? null) === $userId && is_int($time) && $time > 0
    && is_array($lines) && array_is_list($lines) && count($lines) <= 150
    && is_array($rewards) && array_is_list($rewards) && count($rewards) <= 50 && ($lines || $rewards)
    && is_int($orderId) && $orderId >= 0 && (!$rewards || $orderId > 0)
    && in_array($method, ['cash', 'qris', 'gofood'], true) && is_int($tender) && is_int($total)
    && $total >= 0 && $tender >= $total && $tender <= 999999999999999
    && ($method === 'cash' || $tender === $total), 422, 'INVALID_SALE');
  // Preserve the receipt code and payload digest of the cash pilot.
  $code = 'POS-' . strtoupper(str_replace('-', '', $id));
  ensure_sale_cancellation_schema($db);
  $result = pos_android_operation($db, $grant, $id, hash('sha256', $raw), $code,
    function () use ($db, $grant, $code, $branchId, $userId, $time, $lines, $rewards,
      $tender, $total, $method, $orderId, $input): string {
      // A cancellation remains authoritative even if the operation receipt was lost.
      $sale = $db->prepare('SELECT id FROM sales WHERE transaction_code=? LIMIT 1 FOR UPDATE');
      $sale->execute([$code]);
      pos_android_require(!$sale->fetchColumn(), 409, 'IDEMPOTENCY_CONFLICT');
      $cancelled = $db->prepare('SELECT 1 FROM sale_cancellations WHERE transaction_code=?');
      $cancelled->execute([$code]);
      pos_android_require(!$cancelled->fetchColumn(), 409, 'SALE_CANCELLED');

      $saleTime = intdiv($time, 1000);
      $window = $db->prepare("SELECT 1 FROM pos_android_grants WHERE device_id=? AND user_id=? AND branch_id=?
        AND issued_at<=? AND offline_until>=? LIMIT 1");
      $window->execute([$grant['device_id'], $userId, $branchId, $saleTime, $saleTime]);
      pos_android_require($saleTime <= time() + 5 && (bool)$window->fetchColumn(), 409, 'OFFLINE_GRANT_MISMATCH');
      $cart = [];
      $expected = [];
      foreach ($lines as $line) {
        $pid = $line['product_id'] ?? null;
        $qty = $line['qty'] ?? null;
        $price = $line['unit_minor'] ?? null;
        pos_android_require(is_int($pid) && $pid > 0 && !isset($cart[$pid]) && is_int($qty) && $qty >= 1
          && $qty <= 999 && is_int($price) && $price >= 0 && $price <= 999999999999999, 422, 'INVALID_SALE_LINE');
        $cart[$pid] = $qty;
        $expected[$pid] = $line;
      }
      if ($orderId > 0) {
        $order = pos_android_orders($db, $orderId, true)[0] ?? null;
        pos_android_require($order && ($input['order_version'] ?? null) === $order['version'], 409, 'ORDER_CONFLICT');
        $orderCart = [];
        foreach ($order['items'] as $item) {
          $pid = (int)$item['product_id'];
          $orderCart[$pid] = ($orderCart[$pid] ?? 0) + (int)$item['qty'];
        }
        foreach ($orderCart as $pid => $qty) {
          pos_android_require(($cart[$pid] ?? 0) >= $qty, 409, 'ORDER_ITEMS_CONFLICT');
        }
      }

      $products = [];
      $calculated = 0;
      ksort($cart, SORT_NUMERIC);
      $query = $db->prepare("SELECT * FROM products WHERE id=? AND show_on_pos=1 FOR UPDATE");
      foreach ($cart as $pid => $qty) {
        $query->execute([$pid]);
        $product = $query->fetch();
        $line = $expected[$pid];
        pos_android_require((bool)$product, 409, 'PRODUCT_POLICY_CONFLICT');
        $price = pos_minor($product['price']);
        pos_android_require($price === $line['unit_minor'], 409, 'PRICE_CONFLICT');
        $tracked = $product['product_type'] !== 'service' && (int)$product['track_stock'] === 1;
        pos_android_require(($line['policy_version'] ?? null) === pos_android_product_policy($product)
          || (!$tracked && !isset($line['policy_version'])), 409, 'PRODUCT_POLICY_CONFLICT');
        if ($tracked && $product['product_type'] === 'finished_good' && !isset($line['bom_version'])) {
          throw new PosAndroidRequestError('BOM_CONFLICT', 409);
        }
        $products[$pid] = $product;
        $calculated += $price * $qty;
        pos_android_require($calculated <= $total, 422, 'TOTAL_MISMATCH');
      }
      pos_android_require($calculated === $total, 422, 'TOTAL_MISMATCH');
      foreach ($products as $pid => $product) {
        if (isset($expected[$pid]['bom_version'])) {
          $bom = pos_android_bom($db, $branchId, $pid, true)[$pid] ?? null;
          pos_android_require($expected[$pid]['bom_version'] === ($bom['version'] ?? ''), 409, 'BOM_CONFLICT');
        }
      }

      $rewardCart = [];
      $points = [];
      foreach ($rewards as $reward) {
        $rid = $reward['id'] ?? null;
        $qty = $reward['qty'] ?? null;
        $cost = $reward['points_required'] ?? null;
        $productId = $reward['product_id'] ?? null;
        pos_android_require(is_int($rid) && $rid > 0 && !isset($rewardCart[$rid]) && is_int($qty) && $qty > 0
          && $qty <= 999 && is_int($cost) && $cost >= 0 && is_int($productId) && $productId > 0, 422, 'INVALID_REWARD');
        $rewardCart[$rid] = $qty;
        $points[$rid] = ['cost' => $cost, 'product_id' => $productId];
      }
      $posted = pos_post_checkout($db, $branchId, $userId, false, $products, $cart, $rewardCart, [],
        $orderId, $method, null, $code, $saleTime, 'pending', $points);
      if ($posted['total_minor'] !== $total) throw new PosAndroidRequestError('TOTAL_MISMATCH', 409);
      $snapshot = $db->prepare("UPDATE sales s JOIN products p ON p.id=s.product_id
        SET s.pos_product_name=p.name, s.pos_cashier_name=?, s.pos_tender=?, s.pos_occurred_at_ms=? WHERE s.transaction_code=?");
      $snapshot->execute([$grant['cashier_name'], pos_decimal($tender), $time, $code]);
      $snapshotName = $db->prepare("UPDATE sales SET pos_product_name=?
        WHERE transaction_code=? AND product_id=? ORDER BY id LIMIT 1");
      foreach ($expected as $pid => $line) {
        $name = $line['name'] ?? null;
        if (is_string($name) && $name !== '' && mb_strlen($name) <= 180) {
          $snapshotName->execute([$name, $code, $pid]);
        }
      }
      return $code;
    });
  return ['sale_id' => $id, 'transaction_code' => $result];
}

function pos_android_sale_change(PDO $db, array $grant, string $action, array $input, string $raw): array {
  $id = $input['operation_id'] ?? null;
  $code = $input['transaction_code'] ?? null;
  $reason = trim(is_string($input['reason'] ?? null) ? $input['reason'] : '');
  $userId = (int)$grant['user_id'];
  pos_android_require(has_menu_access($userId, 'sales', 'edit'), 403, 'SALES_EDIT_REQUIRED');
  pos_android_require(pos_android_uuid($id) && is_string($code) && preg_match('/^(?:TRX|POS)-[0-9A-Z-]{1,36}$/D', $code)
    && mb_strlen($reason) >= 8 && mb_strlen($reason) <= 255, 422, 'INVALID_SALE_CHANGE');
  $result = pos_android_operation($db, $grant, $id, hash('sha256', $action . ':' . $raw), $code,
    function () use ($db, $grant, $action, $input, $code, $reason, $userId): string {
      $rows = fetch_sale_version_items($code, true);
      pos_android_require($rows && (int)$rows[0]['branch_id'] === (int)$grant['branch_id'], 404, 'SALE_NOT_FOUND');
      pos_android_require((int)$rows[0]['is_active_revision'] === 1 && empty($rows[0]['returned_at']), 409, 'SALE_VERSION_CONFLICT');
      if ($action === 'return') {
        mark_sale_returned($db, $code, $reason);
        return $code;
      }
      pos_android_require(empty($rows[0]['order_id']), 409, 'ORDER_LOYALTY_REVISION_REQUIRED');
      $items = $input['items'] ?? null;
      pos_android_require(is_array($items) && array_is_list($items) && count($items) >= 1 && count($items) <= 150, 422, 'INVALID_SALE_CHANGE');
      $mapped = [];
      $prices = array_column($rows, 'price_each', 'product_id');
      foreach ($items as $item) {
        $pid = $item['product_id'] ?? null;
        $qty = $item['qty'] ?? null;
        pos_android_require(is_int($pid) && isset($prices[$pid]) && !isset($mapped[$pid]) && is_int($qty)
          && $qty >= 1 && $qty <= 999, 422, 'INVALID_SALE_CHANGE');
        $mapped[$pid] = ['product_id' => $pid, 'qty' => $qty, 'price_each' => $prices[$pid]];
      }
      try {
        return revise_sale_transaction($code, ['items' => array_values($mapped), 'reason_category' => 'Lainnya',
          'reason_text' => $reason, 'discount_amount' => $rows[0]['discount_amount'], 'tax_amount' => $rows[0]['tax_amount'],
          'extra_fee' => $rows[0]['extra_fee']], ['id' => $userId]);
      } catch (PDOException $e) {
        throw $e;
      } catch (Exception $e) {
        throw new PosAndroidRequestError('SALE_REVISION_CONFLICT', 409);
      }
    });
  return ['operation_id' => $id, 'transaction_code' => $result];
}

try {
  $config = app_config()['pos_android'] ?? [];
  pos_android_require(($config['enabled'] ?? false) === true && is_array($config['devices'] ?? [])
    && is_int($config['offline_seconds'] ?? null) && is_int($config['sync_seconds'] ?? null)
    && $config['offline_seconds'] > 0 && $config['sync_seconds'] > $config['offline_seconds'], 503, 'POS_DISABLED');
  pos_android_require(pos_android_tls($config), 400, 'HTTPS_REQUIRED');
  pos_android_require(($_SERVER['REQUEST_METHOD'] ?? '') === 'POST', 405, 'METHOD_NOT_ALLOWED');
  $action = $_GET['action'] ?? '';
  $grant = $action === 'login' ? null : pos_android_grant(db(), $config);
  db()->exec("SET time_zone='+07:00'");
  $raw = str_starts_with((string)($_SERVER['CONTENT_TYPE'] ?? ''), 'multipart/form-data')
    ? ($_POST['payload'] ?? null) : file_get_contents('php://input', false, null, 0, 131073);
  pos_android_require(is_string($raw) && strlen($raw) <= 131072, 413, 'PAYLOAD_TOO_LARGE');
  $input = json_decode($raw, true, 16, JSON_THROW_ON_ERROR);
  pos_android_require(is_array($input), 422, 'INVALID_JSON');
  $result = match ($action) {
    'login' => pos_android_login(db(), $input, $config),
    'initial' => pos_android_sync(db(), (int)$grant['branch_id'], null),
    'delta' => is_int($input['cursor'] ?? null)
      ? pos_android_sync(db(), (int)$grant['branch_id'], $input['cursor'])
      : throw new PosAndroidRequestError('INVALID_CURSOR', 422),
    'checkout' => pos_android_checkout(db(), $grant, $input, $raw),
    'revise', 'return' => pos_android_sale_change(db(), $grant, $action, $input, $raw),
    'reconcile_sales' => pos_android_reconcile_sales(db(), (int)$grant['branch_id'], $input),
    'report' => pos_android_report(db(), (int)$grant['branch_id'], $input),
    'stock_opname' => pos_android_stock_opname(db(), $grant, $input, $raw),
    default => throw new PosAndroidRequestError('UNKNOWN_ACTION', 404),
  };
  echo pos_android_json($result);
} catch (PosAndroidRequestError | PosCheckoutConflict | JsonException | PDOException $error) {
  $status = match (true) {
    $error instanceof PosAndroidRequestError => $error->getCode(),
    $error instanceof PosCheckoutConflict => 409,
    $error instanceof JsonException => 422,
    $error instanceof PDOException && in_array((int)($error->errorInfo[1] ?? 0), [1205, 1213], true) => 503,
    default => 500,
  };
  if ($status === 500) error_log('POS Android database error: ' . $error->getCode());
  http_response_code($status);
  echo pos_android_json(['error' => match (true) {
    $error instanceof PosAndroidRequestError => $error->getMessage(),
    $error instanceof PosCheckoutConflict => $error->reason,
    $error instanceof JsonException => 'INVALID_JSON',
    $status === 503 => 'RETRY_TRANSACTION',
    default => 'SERVER_ERROR',
  }]);
} catch (Throwable $error) {
  error_log('POS Android API error: ' . get_class($error) . ' at ' . basename($error->getFile()) . ':' . $error->getLine());
  http_response_code(500);
  echo '{"error":"SERVER_ERROR"}';
}

function pos_android_stock_opname(PDO $db, array $grant, array $input, string $raw): array {
  $id = $input['report_id'] ?? null;
  $items = $input['items'] ?? null;
  $note = $input['note'] ?? '';
  $day = $input['counted_at'] ?? null;
  $timezone = new DateTimeZone('Asia/Jakarta');
  $countedAt = is_string($day) ? DateTimeImmutable::createFromFormat('!Y-m-d H:i:s', $day, $timezone) : false;
  pos_android_require(pos_android_uuid($id) && is_string($note) && strlen($note) <= 500
    && $countedAt && $countedAt->format('Y-m-d H:i:s') === $day
    && $countedAt->getTimestamp() <= time() + 300
    && is_array($items) && array_is_list($items) && count($items) >= 1 && count($items) <= 500, 422, 'INVALID_OPNAME');

  $find = $db->prepare('SELECT branch_id, user_id, payload_hash FROM pos_stock_opname_reports WHERE report_id=?');
  $hash = hash('sha256', $raw);
  $find->execute([$id]);
  if (!$find->fetch()) {
    $product = $db->prepare("SELECT name, base_unit FROM products WHERE id=? AND track_stock=1
      AND product_type IN ('raw_material','finished_good') AND pos_deactivated_at IS NULL");
    $snapshot = [];
    foreach ($items as $item) {
      $productId = $item['product_id'] ?? null;
      $qty = $item['qty'] ?? null;
      pos_android_require(is_int($productId) && $productId > 0 && !isset($snapshot[$productId])
        && is_string($qty) && preg_match('/^\d{1,8}(?:\.\d{1,3})?$/D', $qty) === 1, 422, 'INVALID_OPNAME_ITEM');
      $product->execute([$productId]);
      $row = $product->fetch();
      pos_android_require((bool)$row, 409, 'PRODUCT_POLICY_CONFLICT');
      $snapshot[$productId] = ['product_id' => $productId, 'qty' => $qty, 'name' => $row['name'], 'unit' => $row['base_unit']];
    }
    $insert = $db->prepare('INSERT INTO pos_stock_opname_reports
      (report_id, branch_id, user_id, counted_at, payload_hash, items_json, note) VALUES (?,?,?,?,?,?,?)
      ON DUPLICATE KEY UPDATE report_id=report_id');
    $insert->execute([$id, $grant['branch_id'], $grant['user_id'], $day, $hash, pos_android_json(array_values($snapshot)), $note]);
  }
  $find->execute([$id]);
  $saved = $find->fetch();
  pos_android_require($saved && (int)$saved['branch_id'] === (int)$grant['branch_id']
    && (int)$saved['user_id'] === (int)$grant['user_id'] && hash_equals($saved['payload_hash'], $hash), 409, 'OPNAME_ID_CONFLICT');
  return ['report_id' => $id];
}

function pos_android_report(PDO $db, int $branchId, array $input): array {
  $date = $input['date'] ?? null;
  $day = is_string($date) ? DateTimeImmutable::createFromFormat('!Y-m-d', $date, new DateTimeZone('Asia/Jakarta')) : false;
  pos_android_require($day && $day->format('Y-m-d') === $date, 422, 'INVALID_REPORT_DATE');
  $summary = pos_daily_report_fetch($db, $branchId, $day, true);
  $stmt = $db->prepare("SELECT COALESCE(s.base_sale_code,s.transaction_code) AS base_sale_code, s.transaction_code,
      s.returned_at, s.product_id, COALESCE(s.pos_product_name,p.name) AS name, s.qty, s.price_each, s.order_id
    FROM sales s JOIN products p ON p.id=s.product_id
    WHERE s.branch_id=? AND s.sold_at>=? AND s.sold_at<? AND s.is_active_revision=1 AND s.transaction_code LIKE 'POS-%'
    ORDER BY s.id");
  $stmt->execute([$branchId, $date, $day->modify('+1 day')->format('Y-m-d')]);
  $sales = [];
  foreach ($stmt->fetchAll() as $row) {
    $code = $row['transaction_code'];
    $sales[$code] ??= ['base_sale_code' => $row['base_sale_code'], 'transaction_code' => $code,
      'returned_at' => $row['returned_at'], 'order_id' => $row['order_id'], 'items' => []];
    $sales[$code]['items'][] = ['product_id' => (int)$row['product_id'], 'name' => $row['name'],
      'qty' => (int)$row['qty'], 'unit_minor' => pos_minor($row['price_each'])];
  }
  return ['date' => $date, 'timezone' => 'Asia/Jakarta', 'summary' => $summary, 'sales' => array_values($sales)];
}

/** Reconcile only acknowledged receipts named by this device, within its granted branch. */
function pos_android_reconcile_sales(PDO $db, int $branchId, array $input): array {
  $codes = $input['receipt_codes'] ?? null;
  pos_android_require(is_array($codes) && array_is_list($codes) && count($codes) >= 1
    && count($codes) <= 100, 422, 'INVALID_RECEIPT_CODES');
  foreach ($codes as $code) {
    pos_android_require(is_string($code) && preg_match('/^POS-[0-9A-F]{32}$/D', $code), 422, 'INVALID_RECEIPT_CODES');
  }
  $codes = array_values(array_unique($codes));
  $params = implode(',', array_fill(0, count($codes), '?'));
  $active = $db->prepare("SELECT DISTINCT COALESCE(base_sale_code, transaction_code)
    FROM sales WHERE branch_id=? AND is_active_revision=1 AND returned_at IS NULL
    AND (base_sale_code IN ($params) OR (base_sale_code IS NULL AND transaction_code IN ($params)))");
  $active->execute([$branchId, ...$codes, ...$codes]);
  return ['inactive_receipt_codes' => array_values(array_diff($codes, $active->fetchAll(PDO::FETCH_COLUMN)))];
}
