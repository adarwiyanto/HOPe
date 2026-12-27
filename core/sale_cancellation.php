<?php
require_once __DIR__ . '/inventory.php';

function ensure_sale_cancellation_schema(PDO $db): void {
  $db->exec("CREATE TABLE IF NOT EXISTS sale_cancellations (
    transaction_code VARCHAR(60) PRIMARY KEY,
    actor_id INT NOT NULL,
    customer_id INT NULL,
    needs_points_review TINYINT(1) NOT NULL,
    cancelled_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
}

/** Reverse only recorded effects. A missing snapshot leaves a review marker. */
function reverse_cancelled_sale_loyalty(PDO $db, array $sale): bool {
  $orderId = (int)$sale['order_id'];
  $customerId = (int)$sale['customer_id'];
  if ($orderId) {
    $stmt = $db->prepare("SELECT customer_id FROM orders WHERE id=? FOR UPDATE");
    $stmt->execute([$orderId]);
    $customerId = $customerId ?: (int)$stmt->fetchColumn();
    $db->prepare("UPDATE orders SET status='cancelled' WHERE id=? AND status='completed'")->execute([$orderId]);
  }
  if (!$customerId) {
    return $orderId > 0 || (empty($sale['pos_occurred_at_ms'])
      && ($sale['loyalty_remainder_before'] === null || $sale['loyalty_remainder_after'] === null));
  }

  $stmt = $db->prepare('SELECT loyalty_remainder FROM customers WHERE id=? FOR UPDATE');
  $stmt->execute([$customerId]);
  $current = $stmt->fetchColumn();
  if ($current === false) return true;
  $before = $sale['loyalty_remainder_before'];
  $after = $sale['loyalty_remainder_after'];
  $review = $before === null || $after === null;
  if (!$review && (int)$before !== (int)$after) {
    $stmt = $db->prepare('SELECT 1 FROM sales WHERE customer_id=? AND id>? AND is_active_revision=1
      AND (base_sale_code IS NULL OR base_sale_code<>?) LIMIT 1');
    $stmt->execute([$customerId, $sale['id'], $sale['base_sale_code']]);
    if ((int)$current === (int)$after && !$stmt->fetchColumn()) {
      $current = (int)$before;
    } else {
      $review = true;
    }
  }
  $delta = (int)$sale['loyalty_points_redeemed'] - (int)$sale['loyalty_points_earned'];
  $db->prepare('UPDATE customers SET loyalty_points=loyalty_points+?, loyalty_remainder=? WHERE id=?')
    ->execute([$delta, $current, $customerId]);
  return $review;
}

function cancel_owner_sale(PDO $db, string $code, int $legacyId, int $actorId): array {
  $coded = $code !== '' && !preg_match('/^LEGACY-[0-9]+$/D', $code);
  if (!$coded && ($legacyId <= 0 || ($code !== '' && $code !== 'LEGACY-' . $legacyId))) {
    throw new RuntimeException('Transaksi tidak ditemukan.');
  }
  $db->exec('SET TRANSACTION ISOLATION LEVEL READ COMMITTED');
  $db->beginTransaction();
  try {
    $where = $coded ? 'transaction_code=?' : "id=? AND (transaction_code IS NULL OR transaction_code='')";
    $key = $coded ? $code : $legacyId;
    $stmt = $db->prepare("SELECT * FROM sales WHERE $where AND is_active_revision=1 ORDER BY id FOR UPDATE");
    $stmt->execute([$key]);
    $sales = $stmt->fetchAll();
    if (!$sales) throw new RuntimeException('Transaksi aktif tidak ditemukan.');

    $baseCode = $sales[0]['base_sale_code'] ?: ($coded ? $code : 'LEGACY-' . $legacyId);
    $original = $sales[0];
    if ((int)$original['revision_no'] > 0) {
      $stmt = $db->prepare('SELECT * FROM sales WHERE base_sale_code=? ORDER BY revision_no, id LIMIT 1 FOR UPDATE');
      $stmt->execute([$baseCode]);
      $original = $stmt->fetch() ?: $original;
    }
    $review = reverse_cancelled_sale_loyalty($db, $original);

    $moves = [];
    $stmt = $db->prepare("SELECT * FROM stock_ledger WHERE ref_table='sales' AND ref_id=?
      AND trans_type IN ('admin_sale','pos_sale','sale_revision_apply','sale_revision_rollback') ORDER BY id");
    foreach ($sales as $sale) {
      $stmt->execute([$sale['id']]);
      array_push($moves, ...$stmt->fetchAll());
    }

    $stmt = $db->prepare("SELECT p.id FROM production_headers p JOIN sales_production_links l ON l.production_id=p.id
      WHERE l.transaction_code IN (?,?) AND p.mode_source='pos_auto' AND p.status='posted' ORDER BY p.id FOR UPDATE");
    $stmt->execute([$baseCode, $code]);
    $productionIds = array_unique($stmt->fetchAll(PDO::FETCH_COLUMN));
    $stmt = $db->prepare("SELECT * FROM stock_ledger WHERE ref_table='production_headers' AND ref_id=?
      AND trans_type IN ('pos_sale_autoproduction_consume','pos_sale_autoproduction_output') ORDER BY id");
    foreach ($productionIds as $id) {
      $stmt->execute([$id]);
      $productionMoves = $stmt->fetchAll();
      if (!$productionMoves) throw new RuntimeException('Mutasi stok produksi otomatis tidak ditemukan.');
      array_push($moves, ...$productionMoves);
    }

    $products = array_unique(array_map('intval', array_column($moves, 'product_id')));
    sort($products, SORT_NUMERIC);
    $lockProduct = $db->prepare('SELECT id FROM products WHERE id=? FOR UPDATE');
    foreach ($products as $id) $lockProduct->execute([$id]);

    foreach ($moves as $move) {
      add_stock_ledger([
        'branch_id' => $move['branch_id'], 'product_id' => $move['product_id'],
        'trans_type' => $move['ref_table'] === 'sales' ? 'sale_cancel_stock' : 'sale_cancel_production',
        'ref_table' => $move['ref_table'], 'ref_id' => $move['ref_id'],
        'qty_in' => $move['qty_out'], 'qty_out' => $move['qty_in'], 'unit_cost' => $move['unit_cost'],
        'note' => 'Pembatalan penjualan ' . $baseCode, 'created_by' => $actorId,
      ]);
    }
    $cancelProduction = $db->prepare("UPDATE production_headers SET status='cancelled' WHERE id=?");
    foreach ($productionIds as $id) $cancelProduction->execute([$id]);

    $db->prepare('INSERT INTO sale_cancellations (transaction_code, actor_id, customer_id, needs_points_review) VALUES (?,?,?,?)')
      ->execute([$baseCode, $actorId, $original['customer_id'], (int)$review]);
    $db->prepare("DELETE FROM sales WHERE $where AND is_active_revision=1")->execute([$key]);
    $db->commit();
    return ['code' => $baseCode, 'review' => $review];
  } catch (Throwable $error) {
    if ($db->inTransaction()) $db->rollBack();
    throw $error;
  }
}
