<?php
require_once __DIR__ . '/db.php';
require_once __DIR__ . '/functions.php';
require_once __DIR__ . '/pos_checkout.php';

function ensure_sales_revision_schema(): void {
  static $ensured = false;
  if ($ensured) return;
  $ensured = true;

  $defs = [
    "ALTER TABLE sales ADD COLUMN base_sale_code VARCHAR(60) NULL AFTER transaction_code",
    "ALTER TABLE sales ADD COLUMN revision_suffix VARCHAR(10) NULL AFTER base_sale_code",
    "ALTER TABLE sales ADD COLUMN revision_no INT NOT NULL DEFAULT 0 AFTER revision_suffix",
    "ALTER TABLE sales ADD COLUMN is_active_revision TINYINT(1) NOT NULL DEFAULT 1 AFTER revision_no",
    "ALTER TABLE sales ADD COLUMN revised_from_sale_id INT NULL AFTER is_active_revision",
    "ALTER TABLE sales ADD COLUMN revision_reason_category VARCHAR(80) NULL AFTER revised_from_sale_id",
    "ALTER TABLE sales ADD COLUMN revision_reason_text TEXT NULL AFTER revision_reason_category",
    "ALTER TABLE sales ADD COLUMN revised_by_user_id INT NULL AFTER revision_reason_text",
    "ALTER TABLE sales ADD COLUMN revised_at DATETIME NULL AFTER revised_by_user_id",
    "ALTER TABLE sales ADD COLUMN revision_status VARCHAR(30) NOT NULL DEFAULT 'active' AFTER revised_at",
    "ALTER TABLE sales ADD COLUMN original_sale_id INT NULL AFTER revision_status",
    "ALTER TABLE sales ADD COLUMN customer_name VARCHAR(160) NULL AFTER payment_proof_path",
    "ALTER TABLE sales ADD COLUMN discount_amount DECIMAL(15,2) NOT NULL DEFAULT 0 AFTER total",
    "ALTER TABLE sales ADD COLUMN tax_amount DECIMAL(15,2) NOT NULL DEFAULT 0 AFTER discount_amount",
    "ALTER TABLE sales ADD COLUMN extra_fee DECIMAL(15,2) NOT NULL DEFAULT 0 AFTER tax_amount",
    "ALTER TABLE sales ADD COLUMN grand_total DECIMAL(15,2) NOT NULL DEFAULT 0 AFTER extra_fee",
    "ALTER TABLE sales ADD COLUMN notes TEXT NULL AFTER grand_total",
    "ALTER TABLE sales ADD COLUMN sale_status VARCHAR(30) NOT NULL DEFAULT 'completed' AFTER notes",
  ];
  foreach ($defs as $sql) {
    try { db()->exec($sql); } catch (Throwable $e) {}
  }
  try { db()->exec("CREATE INDEX idx_sales_revision_active ON sales (base_sale_code, is_active_revision, revision_no)"); } catch (Throwable $e) {}
  try { db()->exec("CREATE INDEX idx_sales_original ON sales (original_sale_id)"); } catch (Throwable $e) {}

  try {
    db()->exec("UPDATE sales
      SET base_sale_code = COALESCE(NULLIF(transaction_code,''), CONCAT('LEGACY-', id))
      WHERE base_sale_code IS NULL OR base_sale_code=''");
    db()->exec("UPDATE sales SET revision_no=0 WHERE revision_no IS NULL");
    db()->exec("UPDATE sales SET revision_status='active' WHERE revision_status IS NULL OR revision_status=''");
    db()->exec("UPDATE sales SET grand_total=total WHERE grand_total IS NULL OR grand_total=0");
  } catch (Throwable $e) {}
}

function sale_revision_suffix(int $revisionNo): string {
  if ($revisionNo <= 0) return '';
  $n = $revisionNo;
  $suffix = '';
  while ($n > 0) {
    $n--;
    $suffix = chr(($n % 26) + 65) . $suffix;
    $n = intdiv($n, 26);
  }
  return $suffix;
}

function sale_code_with_revision(string $base, int $revisionNo): string {
  $suffix = sale_revision_suffix($revisionNo);
  return $base . $suffix;
}

function fetch_sale_version_items(string $transactionCode, bool $forUpdate = false): array {
  $sql = "SELECT s.*, p.name AS product_name, p.base_unit, p.product_type, p.track_stock, u.name AS cashier_name,
      ru.name AS revised_by_name, r.role_name AS cashier_role_name
    FROM sales s
    JOIN products p ON p.id=s.product_id
    LEFT JOIN users u ON u.id=s.created_by
    LEFT JOIN users ru ON ru.id=s.revised_by_user_id
    LEFT JOIN roles r ON r.id=u.role_id
    WHERE s.transaction_code=?
    ORDER BY s.id ASC";
  if ($forUpdate) $sql .= " FOR UPDATE";
  $stmt = db()->prepare($sql);
  $stmt->execute([$transactionCode]);
  return $stmt->fetchAll();
}

function sale_version_header(array $items): array {
  if (empty($items)) return [];
  $first = $items[0];
  $subtotal = 0.0;
  foreach ($items as $it) {
    $subtotal += (float)$it['total'];
  }
  $discount = (float)($first['discount_amount'] ?? 0);
  $tax = (float)($first['tax_amount'] ?? 0);
  $fee = (float)($first['extra_fee'] ?? 0);
  $grand = (float)($first['grand_total'] ?? 0);
  if ($grand <= 0) $grand = max(0, $subtotal - $discount + $tax + $fee);
  return [
    'id' => (int)$first['id'],
    'transaction_code' => (string)$first['transaction_code'],
    'base_sale_code' => (string)$first['base_sale_code'],
    'revision_suffix' => (string)($first['revision_suffix'] ?? ''),
    'revision_no' => (int)($first['revision_no'] ?? 0),
    'is_active_revision' => (int)($first['is_active_revision'] ?? 1),
    'sold_at' => (string)$first['sold_at'],
    'customer_name' => (string)($first['customer_name'] ?? ''),
    'cashier_name' => (string)($first['cashier_name'] ?? '-'),
    'cashier_role_name' => (string)($first['cashier_role_name'] ?? '-'),
    'sale_status' => (string)($first['sale_status'] ?? 'completed'),
    'payment_method' => (string)($first['payment_method'] ?? '-'),
    'payment_proof_path' => $first['payment_proof_path'] ?? null,
    'subtotal' => $subtotal,
    'discount_amount' => $discount,
    'tax_amount' => $tax,
    'extra_fee' => $fee,
    'grand_total' => $grand,
    'notes' => (string)($first['notes'] ?? ''),
    'revision_reason_category' => (string)($first['revision_reason_category'] ?? ''),
    'revision_reason_text' => (string)($first['revision_reason_text'] ?? ''),
    'revised_at' => (string)($first['revised_at'] ?? ''),
    'revised_by_name' => (string)($first['revised_by_name'] ?? ''),
    'is_revised' => (int)($first['revision_no'] ?? 0) > 0,
  ];
}

function sale_revision_history(string $baseSaleCode): array {
  $stmt = db()->prepare("SELECT transaction_code FROM sales WHERE base_sale_code=? GROUP BY transaction_code ORDER BY MAX(revision_no) DESC, MAX(id) DESC");
  $stmt->execute([$baseSaleCode]);
  $codes = $stmt->fetchAll();
  $rows = [];
  foreach ($codes as $code) {
    $items = fetch_sale_version_items((string)$code['transaction_code']);
    if (!$items) continue;
    $header = sale_version_header($items);
    $rows[] = $header;
  }
  return $rows;
}

function rollback_sale_stock(string $transactionCode, int $userId, string $reason = ''): void {
  $items = fetch_sale_version_items($transactionCode, true);
  if (!$items) throw new Exception('Transaksi lama tidak ditemukan.');
  $ledger = db()->prepare("SELECT SUM(qty_out) FROM stock_ledger
    WHERE ref_table='sales' AND ref_id=? AND trans_type IN ('admin_sale','pos_sale','sale_revision_apply')");
  foreach ($items as $it) {
    $ledger->execute([$it['id']]);
    $quantity = $ledger->fetchColumn();
    if ($quantity === null) {
      if ((int)$it['revision_no'] === 0 && preg_match('/^(POS|TRX)-/', $transactionCode)) continue;
      if ($it['product_type'] === 'service' || (int)$it['track_stock'] !== 1) continue;
      $quantity = $it['qty'];
    }
    add_stock_ledger([
      'branch_id' => (int)($it['branch_id'] ?? active_branch_id()),
      'product_id' => (int)$it['product_id'],
      'trans_type' => 'sale_revision_rollback',
      'ref_table' => 'sales',
      'ref_id' => (int)$it['id'],
      'qty_in' => (float)$quantity,
      'qty_out' => 0,
      'unit_cost' => null,
      'note' => 'Rollback revisi ' . $transactionCode . ($reason !== '' ? ' - ' . $reason : ''),
      'created_by' => $userId,
    ]);
  }
}

function sale_revision_stock_quantities(PDO $db, array $items, int $branchId): array {
  $quantities = [];
  foreach ($items as $item) {
    $pid = (int)$item['product_id'];
    $quantities[$pid] = ($quantities[$pid] ?? 0) + (int)$item['qty'];
  }
  ksort($quantities, SORT_NUMERIC);
  $query = $db->prepare("SELECT product_type, track_stock, sale_to_base_factor FROM products WHERE id=? FOR UPDATE");
  $factors = [];
  foreach ($quantities as $pid => $qty) {
    $query->execute([$pid]);
    $product = $query->fetch();
    if (!$product) throw new RuntimeException('Produk tidak ditemukan saat revisi.');
    if ($product['product_type'] === 'service' || (int)$product['track_stock'] !== 1) continue;
    $factor = (float)$product['sale_to_base_factor'];
    if (branch_stock($branchId, $pid) < round($qty * $factor, 4)) {
      throw new RuntimeException('Stok tidak cukup untuk produk ID ' . $pid . ' saat revisi.');
    }
    $factors[$pid] = $factor;
  }
  return $factors;
}

function mark_sale_returned(PDO $db, string $code, string $reason): void {
  $stmt = $db->prepare("UPDATE sales SET return_reason=?, returned_at=NOW()
    WHERE transaction_code=? AND is_active_revision=1 AND returned_at IS NULL");
  $stmt->execute([$reason, $code]);
  if ($stmt->rowCount() === 0) throw new RuntimeException('Transaksi aktif sudah diretur atau tidak ditemukan.');
}

function revise_sale_transaction(string $sourceTransactionCode, array $payload, array $actor): string {
  $db = db();
  $ownsTransaction = !$db->inTransaction();
  if ($ownsTransaction) {
    ensure_sales_revision_schema();
    $db->exec("SET TRANSACTION ISOLATION LEVEL READ COMMITTED");
    $db->beginTransaction();
  }
  try {
    $oldItems = fetch_sale_version_items($sourceTransactionCode, true);
    if (!$oldItems) throw new Exception('Transaksi tidak ditemukan.');
    $oldHeader = sale_version_header($oldItems);
    if ((int)$oldHeader['is_active_revision'] !== 1 || !empty($oldItems[0]['returned_at'])) {
      throw new Exception('Hanya versi aktif yang bisa direvisi.');
    }

    $baseCode = $oldHeader['base_sale_code'] ?: $sourceTransactionCode;
    $stmtRev = $db->prepare("SELECT MAX(revision_no) AS max_rev FROM sales WHERE base_sale_code=? FOR UPDATE");
    $stmtRev->execute([$baseCode]);
    $maxRev = (int)($stmtRev->fetch()['max_rev'] ?? 0);
    $newRevNo = $maxRev + 1;
    $newSuffix = sale_revision_suffix($newRevNo);
    $newCode = $baseCode . $newSuffix;
    if (strlen($newCode) > 40) throw new RuntimeException('Kode revisi melampaui batas.');

    $reasonCategory = trim((string)($payload['reason_category'] ?? ''));
    $reasonText = trim((string)($payload['reason_text'] ?? ''));

    rollback_sale_stock($sourceTransactionCode, (int)$actor['id'], $reasonCategory);

    $upd = $db->prepare("UPDATE sales
      SET is_active_revision=0, revision_status='superseded', revised_by_user_id=?, revised_at=NOW(),
          revision_reason_category=?, revision_reason_text=?
      WHERE transaction_code=?");
    $upd->execute([(int)$actor['id'], $reasonCategory !== '' ? $reasonCategory : null, $reasonText !== '' ? $reasonText : null, $sourceTransactionCode]);

    $newItems = $payload['items'] ?? [];
    if (empty($newItems)) throw new Exception('Item transaksi baru wajib ada.');

    $soldAt = (string)($payload['sold_at'] ?? $oldHeader['sold_at']);
    $customerName = trim((string)($payload['customer_name'] ?? $oldHeader['customer_name']));
    $paymentMethod = trim((string)($payload['payment_method'] ?? $oldHeader['payment_method']));
    if (!in_array($paymentMethod, ['cash','qris','gofood','transfer','card'], true)) $paymentMethod = 'cash';
    $notes = trim((string)($payload['notes'] ?? $oldHeader['notes']));
    $discount = pos_minor((string)($payload['discount_amount'] ?? 0));
    $tax = pos_minor((string)($payload['tax_amount'] ?? 0));
    $fee = pos_minor((string)($payload['extra_fee'] ?? 0));
    $subtotal = 0;
    foreach ($newItems as &$item) {
      $qty = filter_var($item['qty'] ?? null, FILTER_VALIDATE_INT);
      $price = pos_minor((string)($item['price_each'] ?? 0));
      $itemDiscount = pos_minor((string)($item['item_discount'] ?? 0));
      if (!$qty || $qty < 1 || (int)($item['product_id'] ?? 0) <= 0) throw new RuntimeException('Item tidak valid.');
      $line = $qty * $price;
      if (!is_int($line) || $line > 999999999999999) throw new RuntimeException('Nilai item melebihi batas.');
      $item['qty'] = $qty;
      $item['price_each'] = pos_decimal($price);
      $item['line_minor'] = max(0, $line - $itemDiscount);
      $subtotal += $item['line_minor'];
      if ($subtotal > 999999999999999) throw new RuntimeException('Total revisi melebihi batas.');
    }
    unset($item);
    $grand = max(0, $subtotal - $discount + $tax + $fee);
    if ($grand > 999999999999999) throw new RuntimeException('Total revisi melebihi batas.');
    $branchId = (int)($oldItems[0]['branch_id'] ?? active_branch_id());
    $stockFactors = sale_revision_stock_quantities($db, $newItems, $branchId);

    $ins = $db->prepare("INSERT INTO sales
      (transaction_code, base_sale_code, revision_suffix, revision_no, is_active_revision, revised_from_sale_id,
       revision_reason_category, revision_reason_text, revised_by_user_id, revised_at, revision_status, original_sale_id,
       product_id, branch_id, qty, price_each, total, discount_amount, tax_amount, extra_fee, grand_total,
       payment_method, payment_proof_path, customer_name, notes, sale_status, created_by, sold_at)
      VALUES (?,?,?,?,?,?,?,?,?,NOW(),'active',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");

    $sourceId = (int)$oldHeader['id'];
    $originalId = (int)($oldItems[0]['original_sale_id'] ?? $sourceId);
    $snapshots = array_column($oldItems, 'pos_product_name', 'product_id');
    foreach ($newItems as $it) {
      $ins->execute([
        $newCode,
        $baseCode,
        $newSuffix !== '' ? $newSuffix : null,
        $newRevNo,
        1,
        $sourceId,
        $reasonCategory !== '' ? $reasonCategory : null,
        $reasonText !== '' ? $reasonText : null,
        (int)$actor['id'],
        $originalId,
        (int)$it['product_id'],
        $branchId,
        $it['qty'],
        $it['price_each'],
        pos_decimal($it['line_minor']),
        pos_decimal($discount),
        pos_decimal($tax),
        pos_decimal($fee),
        pos_decimal($grand),
        $paymentMethod,
        $oldItems[0]['payment_proof_path'] ?? null,
        $customerName !== '' ? $customerName : null,
        $notes !== '' ? $notes : null,
        $oldItems[0]['sale_status'] ?? 'completed',
        (int)($oldItems[0]['created_by'] ?? $actor['id']),
        $soldAt,
      ]);
      $newId = (int)$db->lastInsertId();
      $pid = (int)$it['product_id'];
      if (isset($stockFactors[$pid])) {
        add_stock_ledger(['branch_id' => $branchId, 'product_id' => $pid, 'trans_type' => 'sale_revision_apply',
          'ref_table' => 'sales', 'ref_id' => $newId, 'qty_out' => round($it['qty'] * $stockFactors[$pid], 4),
          'note' => 'Apply revisi ' . $newCode, 'created_by' => (int)$actor['id']]);
      }
      if (array_key_exists('pos_product_name', $oldItems[0])) {
        $db->prepare("UPDATE sales SET pos_product_name=?, pos_cashier_name=?, pos_tender=?, pos_occurred_at_ms=? WHERE id=?")
          ->execute([$snapshots[$pid] ?? null, $oldItems[0]['pos_cashier_name'], $oldItems[0]['pos_tender'],
            $oldItems[0]['pos_occurred_at_ms'], $newId]);
      }
    }
    if (!empty($oldItems[0]['order_id']) || !empty($oldItems[0]['customer_id'])) {
      $original = $oldItems[0];
      $db->prepare("UPDATE sales SET order_id=?, customer_id=?, loyalty_points_earned=?, loyalty_points_redeemed=?,
        loyalty_remainder_before=?, loyalty_remainder_after=? WHERE transaction_code=?")
        ->execute([$original['order_id'], $original['customer_id'], $original['loyalty_points_earned'],
          $original['loyalty_points_redeemed'], $original['loyalty_remainder_before'], $original['loyalty_remainder_after'], $newCode]);
    }

    if ($ownsTransaction) $db->commit();
    return $newCode;
  } catch (Throwable $e) {
    if ($ownsTransaction && $db->inTransaction()) $db->rollBack();
    throw $e;
  }
}
