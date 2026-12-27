<?php
require_once __DIR__ . '/pos_checkout.php';
require_once __DIR__ . '/../config/upload.php';

function pos_android_json(mixed $data): string {
  return json_encode($data, JSON_UNESCAPED_UNICODE | JSON_THROW_ON_ERROR);
}

function pos_android_version(mixed $data): string {
  return hash('sha256', pos_android_json($data));
}

function pos_android_product_policy(array $row): string {
  return pos_android_version([$row['product_type'], (int)$row['track_stock'], (int)$row['allow_bom'],
    $row['base_unit'], $row['sale_unit'], $row['sale_to_base_factor']]);
}

function pos_android_product(array $row): array {
  $row['id'] = (int)$row['id'];
  $row['category'] = (string)$row['category'];
  $row['unit_minor'] = pos_minor($row['price']);
  $row['image_url'] = upload_url($row['image_path']);
  // Uploads made by the website have a new immutable filename on every replacement.
  $row['image_version'] = $row['image_url'] === '' ? '' : pos_android_version($row['image_path']);
  $row['policy_version'] = pos_android_product_policy($row);
  return $row;
}

function pos_android_bom(PDO $db, int $branchId, ?int $productId = null, bool $lock = false): array {
  $sql = "SELECT id, finished_product_id, branch_id, bom_code, bom_name, yield_qty, created_at, updated_at
    FROM bom_headers WHERE is_active=1 AND (branch_id IS NULL OR branch_id=?)";
  if ($productId !== null) $sql .= " AND finished_product_id=?";
  $sql .= " ORDER BY finished_product_id, branch_id IS NULL, id DESC";
  $stmt = $db->prepare($sql . ($lock ? ' FOR UPDATE' : ''));
  $stmt->execute($productId === null ? [$branchId] : [$branchId, $productId]);
  $headers = $stmt->fetchAll();
  $byProduct = [];
  $items = $db->prepare("SELECT bi.id, bi.material_product_id, bi.qty_per_yield, bi.wastage_pct, bi.unit_note,
      bi.updated_at, p.name, p.product_type, p.base_unit
    FROM bom_items bi JOIN products p ON p.id=bi.material_product_id
    WHERE bi.bom_id=? ORDER BY bi.sort_order, bi.id" . ($lock ? ' FOR UPDATE' : ''));
  foreach ($headers as $header) {
    $pid = (int)$header['finished_product_id'];
    if (isset($byProduct[$pid])) continue;
    $items->execute([$header['id']]);
    $header['items'] = $items->fetchAll();
    $header['version'] = pos_android_version($header);
    $byProduct[$pid] = $header;
  }
  return $byProduct;
}

function pos_android_orders(PDO $db, ?int $orderId = null, bool $lock = false): array {
  $sql = "SELECT o.id, o.order_code, o.customer_id, o.status, o.created_at, c.name, c.loyalty_points
    FROM orders o JOIN customers c ON c.id=o.customer_id WHERE o.status='pending'";
  if ($orderId !== null) $sql .= " AND o.id=?";
  $orders = $db->prepare($sql . ' ORDER BY o.id' . ($lock ? ' FOR UPDATE' : ''));
  $orders->execute($orderId === null ? [] : [$orderId]);
  $rows = $orders->fetchAll();
  $lines = $db->prepare("SELECT id, product_id, qty, price_each FROM order_items WHERE order_id=? ORDER BY id"
    . ($lock ? ' FOR UPDATE' : ''));
  foreach ($rows as &$row) {
    $lines->execute([$row['id']]);
    $row['items'] = $lines->fetchAll();
    $row['version'] = pos_android_version([$row['id'], $row['customer_id'], $row['status'], $row['items']]);
  }
  unset($row);
  return $rows;
}

function pos_android_sync(PDO $db, int $branchId, ?int $cursor): array {
  $db->exec("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ");
  $db->beginTransaction();
  try {
    $head = (int)$db->query("SELECT seq FROM pos_android_sync_clock WHERE id=1")->fetchColumn();
    if ($cursor !== null && ($cursor < 0 || $cursor > $head)) {
      throw new PosAndroidRequestError('SYNC_RESET_REQUIRED', 409);
    }
    $sections = [];
    $ids = [];
    if ($cursor !== null) {
      $changes = $db->prepare("SELECT topic, entity_id FROM pos_android_changes WHERE seq>? ORDER BY seq");
      $changes->execute([$cursor]);
      foreach ($changes->fetchAll() as $change) {
        $id = (int)$change['entity_id'];
        if ($change['topic'] === 'catalog') {
          $ids[] = $id;
        } elseif ($change['topic'] !== 'stock' || $id === $branchId) {
          $sections[$change['topic']] = true;
        }
      }
    }
    $result = ['cursor' => $head, 'full' => $cursor === null, 'products' => [], 'removed_product_ids' => []];
    if ($cursor === null || $ids) {
      $stmt = $db->prepare("SELECT * FROM products WHERE show_on_pos=1"
        . ($ids ? ' AND id IN (' . implode(',', array_fill(0, count($ids), '?')) . ')' : '') . ' ORDER BY id');
      $stmt->execute($ids);
      $result['products'] = array_map('pos_android_product', $stmt->fetchAll());
      $result['removed_product_ids'] = array_values(array_diff($ids, array_column($result['products'], 'id')));
    }
    if ($cursor === null || isset($sections['categories'])) {
      $result['categories'] = $db->query("SELECT * FROM product_categories ORDER BY id")->fetchAll();
    }
    $result['opname_products'] = $db->query("SELECT id, name, base_unit FROM products
      WHERE track_stock=1 AND product_type IN ('raw_material','finished_good') AND pos_deactivated_at IS NULL
      ORDER BY name, id")->fetchAll();
    if ($cursor === null || isset($sections['stock'])) {
      $stock = $db->prepare("SELECT product_id, SUM(qty_in-qty_out) AS base_qty FROM stock_ledger
        WHERE branch_id=? GROUP BY product_id ORDER BY product_id");
      $stock->execute([$branchId]);
      $result['stock'] = $stock->fetchAll();
    }
    if ($cursor === null || isset($sections['bom'])) {
      $result['bom'] = array_values(pos_android_bom($db, $branchId));
    }
    if ($cursor === null || isset($sections['loyalty'])) {
      $result['loyalty'] = $db->query("SELECT lr.*, p.name FROM loyalty_rewards lr JOIN products p ON p.id=lr.product_id
        WHERE p.pos_deactivated_at IS NULL ORDER BY lr.id")->fetchAll();
    }
    if ($cursor === null || isset($sections['orders'])) {
      $result['orders'] = pos_android_orders($db);
    }
    if ($cursor === null || isset($sections['policy'])) {
      $result['policy'] = ['auto_production' => setting('pos_autoproduction_enabled', '1') === '1',
        'loyalty_point_value' => (int)setting('loyalty_point_value', '0'),
        'loyalty_remainder_mode' => setting('loyalty_remainder_mode', 'discard')];
    }
    if ($cursor !== null) {
      $reports = $db->prepare("SELECT business_day FROM pos_android_report_days WHERE branch_id=? AND seq>? ORDER BY business_day");
      $reports->execute([$branchId, $cursor]);
      $result['report_days'] = $reports->fetchAll(PDO::FETCH_COLUMN);
    }
    $db->commit();
    return $result;
  } catch (Throwable $error) {
    if ($db->inTransaction()) $db->rollBack();
    throw $error;
  }
}
